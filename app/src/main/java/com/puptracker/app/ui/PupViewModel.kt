package com.puptracker.app.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.puptracker.app.core.*
import com.puptracker.app.data.PupRepository
import com.puptracker.app.data.RepoEvent
import com.puptracker.app.data.RepoSnapshot
import com.puptracker.app.data.SyncHub
import com.puptracker.app.mesh.MeshCoordinator
import com.puptracker.app.mesh.QrKeyExchange
import com.puptracker.app.sync.LanSync
import com.puptracker.app.sync.ProofFiles
import com.puptracker.app.system.CaptureProvider
import com.puptracker.app.system.LiveAlerts
import com.puptracker.app.system.PhotoCrop
import com.puptracker.app.system.ProofAudioPlayer
import com.puptracker.app.system.ProofAudioRecorder
import com.puptracker.app.system.ReminderScheduler
import com.puptracker.app.system.SoundAndHaptics
import com.puptracker.app.updates.ReleaseChannel
import com.puptracker.app.updates.UpdateInterval
import com.puptracker.app.updates.UpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.security.SecureRandom

class PupViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val repo = PupRepository.get(app)
    private val lanSync = SyncHub.lanSync(app)
    private val mesh = MeshCoordinator.get(app)
    private val updateManager = UpdateManager.get(app)
    private val recorder = ProofAudioRecorder(app)
    private val audioPlayer = ProofAudioPlayer(app)
    private val secureRandom = SecureRandom()

    private val _dialog = MutableStateFlow<PupDialog?>(null)
    private val _proofDraft = MutableStateFlow(ProofDraft())
    private val _playingAudioId = MutableStateFlow<String?>(null)
    private val _fullScreenPhotoId = MutableStateFlow<String?>(null)
    private val _relayFeedback = MutableStateFlow("")
    private val _communityRelayFeedback = MutableStateFlow("")
    private val _clipboardInvite = MutableStateFlow<ClipboardInvitePrompt?>(null)
    private val _effects = MutableSharedFlow<UiOneShot>(extraBufferCapacity = 32)
    val effects: SharedFlow<UiOneShot> = _effects.asSharedFlow()

    private var recordTickerJob: Job? = null
    private var lastIgnoredClipboard = ""
    @Volatile
    private var pendingInstallAfterUnknownSources = false

    private val localOverlay = combine(
        _dialog,
        _proofDraft,
        _playingAudioId,
        _fullScreenPhotoId,
        _relayFeedback,
        _communityRelayFeedback,
        _clipboardInvite
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        OverlayTuple(
            arr[0] as PupDialog?,
            arr[1] as ProofDraft,
            arr[2] as String?,
            arr[3] as String?,
            arr[4] as String,
            arr[5] as String,
            arr[6] as ClipboardInvitePrompt?
        )
    }

    private data class OverlayTuple(
        val dialog: PupDialog?,
        val proofDraft: ProofDraft,
        val playingAudioId: String?,
        val fullPhotoId: String?,
        val relayFeedback: String,
        val communityRelayFeedback: String,
        val clipboardInvite: ClipboardInvitePrompt?
    )

    val uiState: StateFlow<PupUiState> = combine(
        repo.snapshot,
        localOverlay,
        mesh.diagnostics,
        updateManager.status
    ) { snap, ov, meshDiag, upd ->
        PupUiState(
            book = snap.book,
            activeRelId = snap.activeRelId,
            state = snap.state,
            sync = parseSyncStatus(snap),
            mesh = meshDiag,
            updates = upd,
            isLiveListening = snap.isLiveListening,
            activeDialog = ov.dialog,
            proofDraft = ov.proofDraft,
            playingAudioId = ov.playingAudioId,
            fullScreenPhotoId = ov.fullPhotoId,
            relayCheckFeedback = ov.relayFeedback,
            communityRelayFeedback = ov.communityRelayFeedback,
            clipboardInvite = ov.clipboardInvite,
            exactAlarmSupported = Build.VERSION.SDK_INT >= 31,
            exactAlarmsGranted = ReminderScheduler.canUseExactAlarms(app)
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PupUiState())

    init {
        viewModelScope.launch {
            repo.events.collect { ev ->
                when (ev) {
                    is RepoEvent.Toast -> _effects.tryEmit(UiOneShot.Toast(ev.message))
                    is RepoEvent.PlaySound -> {
                        val s = repo.snapshot.value.state.settings
                        SoundAndHaptics.playClickBurst(app, ev.count, s.sound, s.volume.toFloat())
                        if (ev.buzzPulses > 0) SoundAndHaptics.buzz(app, ev.buzzPulses)
                    }
                    is RepoEvent.SyncEvent -> onSyncEvent(ev.type, ev.data)
                }
            }
        }
    }

    private fun onSyncEvent(type: String, data: JSONObject) {
        when (type) {
            "relayCheck" -> {
                _relayFeedback.value = if (data.optBoolean("ok")) {
                    "Relay ${data.optString("relay")} answered in ${data.optString("ms")} ms."
                } else {
                    data.optString("error", "Relay unreachable")
                }
            }
            "remoteTest" -> {
                if (data.optBoolean("ok")) {
                    _effects.tryEmit(UiOneShot.Toast("Partner reachable (${data.optString("via", "direct")})!"))
                } else if (data.optString("waiting") == "1") {
                    _effects.tryEmit(UiOneShot.Toast("Waiting for next sync window…"))
                } else {
                    _effects.tryEmit(UiOneShot.Toast(data.optString("error", "Couldn't reach partner.")))
                }
            }
            "pairResult" -> {
                if (data.optBoolean("ok")) {
                    if (_dialog.value is PupDialog.PairingNearby || _dialog.value is PupDialog.PairingLocalCode || _dialog.value is PupDialog.PairingRemote) {
                        _dialog.value = null
                    }
                } else {
                    val err = data.optString("error")
                    if (err.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast(err))
                }
            }
            "relaysAdopted" -> {
                val relays = data.optString("relays")
                if (relays.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast("Adopted partner relay: $relays"))
            }
        }
    }

    fun selectRelationship(relId: String) = repo.selectRelationship(relId)
    fun openDialog(dialog: PupDialog) {
        if (dialog is PupDialog.ProofHandIn) {
            _proofDraft.value = ProofDraft(taskId = dialog.task.id)
        }
        _dialog.value = dialog
    }

    fun closeDialog() {
        if (recorder.isRecording) stopRecording(keep = false)
        audioPlayer.stop()
        _playingAudioId.value = null
        _dialog.value = null
    }

    fun showFullPhoto(photoId: String?) {
        _fullScreenPhotoId.value = photoId
    }

    fun openHandInForTaskId(taskId: String) {
        val task = repo.snapshot.value.state.tasks.find { it.id == taskId && !it.deleted } ?: return
        openDialog(PupDialog.ProofHandIn(task))
    }

    // ---- Tasks & Routines ----

    fun saveTask(editingId: String?, title: String, due: String, points: Int, note: String, repeat: RepeatRule, proof: ProofSpec?): String? {
        val res = repo.mutate { st, ctx ->
            if (editingId == null) PupCore.addTask(st, title, due, points, note, repeat, proof, ctx)
            else PupCore.updateTask(st, editingId, title, due, points, note, repeat, proof, ctx)
        }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check task details."
        _effects.tryEmit(UiOneShot.Toast(if (editingId == null) "Task added 🐾" else "Task updated"))
        closeDialog()
        return null
    }

    fun deleteTask(id: String) {
        repo.mutate { st, ctx -> PupCore.deleteTask(st, id, ctx) }
        _effects.tryEmit(UiOneShot.Toast("Task removed"))
    }

    fun completeTask(task: PupTask) {
        if (PupCore.needsProof(task) && !PupCore.canSkipProof(repo.snapshot.value.state, repo.snapshot.value.state.deviceId)) {
            openDialog(PupDialog.ProofHandIn(task))
            return
        }
        val res = repo.mutate { st, ctx -> PupCore.completeTask(st, task.id, ctx) }
        if (res.ok) {
            playConfiguredSound("chime", 1)
            val ptsMsg = if (res.points > 0) " +${res.points} pts!" else ""
            _effects.tryEmit(UiOneShot.Toast("Done!$ptsMsg 🐾"))
        } else if (res.reason == "proof") {
            openDialog(PupDialog.ProofHandIn(task))
        }
    }

    fun reopenTask(id: String) {
        val res = repo.mutate { st, ctx -> PupCore.reopenTask(st, id, ctx) }
        if (res.ok) _effects.tryEmit(UiOneShot.Toast("Reopened"))
    }

    fun forgiveMiss(taskId: String) {
        val res = repo.mutate { st, ctx -> LedgerProgress.forgiveMiss(st, taskId, ctx) }
        if (res.ok) _effects.tryEmit(UiOneShot.Toast(if (res.points > 0) "Forgiven (+${res.points} pts restored)" else "Forgiven"))
        else if (res.reason.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast(res.reason))
    }

    fun saveRoutine(editingId: String?, title: String, emoji: String, days: List<Int>, by: String, bonus: Int, steps: List<Validation.RoutineStepInput>, active: Boolean): String? {
        val res = repo.mutate { st, ctx ->
            PupCore.saveRoutine(st, editingId, title, emoji, days, by, bonus, steps, active, ctx)
        }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check routine details."
        _effects.tryEmit(UiOneShot.Toast(if (editingId == null) "Routine added 🔁" else "Routine saved"))
        closeDialog()
        return null
    }

    fun deleteRoutine(id: String) {
        repo.mutate { st, ctx -> PupCore.deleteRoutine(st, id, ctx) }
        _effects.tryEmit(UiOneShot.Toast("Routine removed"))
    }

    // ---- Proof Photos & Voice ----

    fun addProofPhotoFromUri(uri: Uri) {
        val draft = _proofDraft.value
        if (draft.photos.size >= PupLimits.PROOF_PHOTOS_MAX) {
            _effects.tryEmit(UiOneShot.Toast("Up to ${PupLimits.PROOF_PHOTOS_MAX} photos."))
            return
        }
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                try {
                    val bytes = PhotoCrop.toProofJpeg(app.contentResolver, uri)
                    val fid = ProofFiles.newId("ph", secureRandom)
                    LanSync.proofFiles(app).write(fid, bytes)
                    fid
                } catch (_: Exception) {
                    null
                }
            }
            if (id != null) {
                _proofDraft.update { it.copy(photos = it.photos + id) }
            } else {
                _effects.tryEmit(UiOneShot.Toast("Couldn't read that picture."))
            }
        }
    }

    fun handleCameraShotCaptured(ok: Boolean) {
        val f = CaptureProvider.shotFile(app)
        if (ok && f.isFile && f.length() > 0L) {
            addProofPhotoFromUri(Uri.fromFile(f))
        }
        f.delete()
    }

    fun requestCameraForProof() {
        _effects.tryEmit(UiOneShot.RequestCamera)
    }

    fun removeProofPhoto(photoId: String) {
        _proofDraft.update { it.copy(photos = it.photos.filter { id -> id != photoId }) }
        LanSync.proofFiles(app).delete(photoId)
    }

    fun updateProofNote(note: String) {
        _proofDraft.update { it.copy(note = note.take(PupLimits.PROOF_NOTE)) }
    }

    fun toggleRecordProofAudio(hasMicPermission: Boolean) {
        if (recorder.isRecording) {
            stopRecording(keep = true)
            return
        }
        if (!hasMicPermission) {
            _effects.tryEmit(UiOneShot.RequestAudio)
            return
        }
        startRecordingNow()
    }

    fun onMicPermissionGranted() = startRecordingNow()

    private fun startRecordingNow() {
        if (recorder.isRecording) return
        audioPlayer.stop()
        _playingAudioId.value = null
        val err = recorder.start {
            viewModelScope.launch { stopRecording(keep = true) }
        }
        if (err != null) {
            _effects.tryEmit(UiOneShot.Toast(err))
            return
        }
        _proofDraft.update { it.copy(isRecording = true, recordingElapsedMs = 0L) }
        recordTickerJob?.cancel()
        recordTickerJob = viewModelScope.launch {
            while (recorder.isRecording) {
                _proofDraft.update { it.copy(recordingElapsedMs = recorder.elapsedMs()) }
                delay(200)
            }
        }
    }

    private fun stopRecording(keep: Boolean) {
        recordTickerJob?.cancel()
        val res = recorder.stop(keep)
        _proofDraft.update {
            it.copy(
                isRecording = false,
                recordingElapsedMs = 0L,
                audioId = if (res?.ok == true && res.id != null) res.id else it.audioId
            )
        }
        if (res != null && !res.ok && res.error != null) {
            _effects.tryEmit(UiOneShot.Toast(res.error))
        }
    }

    fun removeProofAudio() {
        val old = _proofDraft.value.audioId
        _proofDraft.update { it.copy(audioId = "") }
        if (old.isNotEmpty()) LanSync.proofFiles(app).delete(old)
    }

    fun togglePlayAudio(audioId: String) {
        if (_playingAudioId.value == audioId) {
            audioPlayer.stop()
            _playingAudioId.value = null
            return
        }
        val started = audioPlayer.play(audioId) {
            viewModelScope.launch { _playingAudioId.value = null }
        }
        if (started) {
            _playingAudioId.value = audioId
        } else {
            _effects.tryEmit(UiOneShot.Toast("Audio clip isn't downloaded yet — tap Sync or wait a moment."))
            repo.fetchMissingProofMedia(silent = true)
        }
    }

    fun submitProofDraft(): String? {
        if (recorder.isRecording) stopRecording(keep = true)
        val draft = _proofDraft.value
        val res = repo.mutate { st, ctx ->
            PupCore.submitProof(st, draft.taskId, draft.photos, draft.audioId, draft.note, ctx)
        }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Add required proof first."
        playConfiguredSound("chime", 1)
        _effects.tryEmit(UiOneShot.Toast(if (res.reason == "completed") "Done! +${res.points} pts 🐾" else "Handed in for review 📸"))
        closeDialog()
        return null
    }

    fun reviewProof(subId: String, approve: Boolean, reply: String) {
        val res = repo.mutate { st, ctx -> PupCore.reviewProof(st, subId, approve, reply, ctx) }
        if (res.ok) {
            playConfiguredSound(if (approve) "chime" else "pop", 1)
            _effects.tryEmit(UiOneShot.Toast(if (approve) "Approved! ✅" else "Sent back ↩️"))
            closeDialog()
        } else {
            _effects.tryEmit(UiOneShot.Toast(res.errors.firstOrNull()?.message ?: "Could not review proof."))
        }
    }

    fun withdrawProof(subId: String) {
        repo.mutate { st, ctx -> PupCore.withdrawProof(st, subId, ctx) }
        _effects.tryEmit(UiOneShot.Toast("Withdrawn"))
    }

    // ---- Rewards & Requests ----

    fun saveReward(editingId: String?, title: String, cost: Int, emoji: String, desc: String): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.saveReward(st, editingId, title, cost, emoji, desc, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check reward details."
        _effects.tryEmit(UiOneShot.Toast(if (editingId == null) "Reward added 🎁" else "Reward updated"))
        closeDialog()
        return null
    }

    fun deleteReward(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.deleteReward(st, id, ctx) }

    fun redeemOrRequestReward(reward: PupReward) {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.redeemReward(st, reward.id, ctx) }
        when {
            res.ok -> {
                playConfiguredSound("chime", 1)
                _effects.tryEmit(UiOneShot.Toast("Redeemed ${reward.title}! 🎁"))
            }
            res.reason == "request" -> openDialog(PupDialog.RequestComposer(preselectedReward = reward))
            res.reason == "insufficient" -> _effects.tryEmit(UiOneShot.Toast("Need ${res.needed} more points."))
        }
    }

    fun sendRequest(kind: String, rewardId: String, text: String): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.sendRequest(st, kind, rewardId, text, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check request."
        _effects.tryEmit(UiOneShot.Toast("Sent request to partner 🙋"))
        closeDialog()
        return null
    }

    fun answerRequest(id: String, approve: Boolean, reply: String = "") {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.answerRequest(st, id, approve, reply, ctx) }
        if (res.ok) _effects.tryEmit(UiOneShot.Toast(if (approve) "Approved ✅" else "Declined"))
        else _effects.tryEmit(UiOneShot.Toast(res.errors.firstOrNull()?.message ?: "Couldn't answer request."))
    }

    fun withdrawRequest(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.withdrawRequest(st, id, ctx) }

    // ---- Check-ins, Notes, Clicks & Letters ----

    fun quickCheckin(color: String, mood: Int = 0, needs: List<String> = emptyList(), note: String = "", isPrivate: Boolean = false) {
        val dirty = linkedSetOf<String>()
        val res = repo.mutateBook(dirty) { book, _, now ->
            var last: CheckinResult = CheckinResult(false)
            for (st in SyncMerge.bookStates(book)) {
                last = PupCoreFeatures.addCheckin(st, color, mood, needs, note, isPrivate, PupContext(now, st.deviceId))
                if (last.ok) SyncMerge.relKey(st).takeIf { it.isNotEmpty() }?.let { dirty.add(it) }
            }
            last
        }
        if (res.ok) {
            SoundAndHaptics.buzz(app, 1)
            val msg = when (color) {
                "red" -> "🔴 Red saved — reminders paused gently 🌙"
                "yellow" -> "🟡 Yellow saved — take things gently."
                else -> "🟢 Green check-in saved 🐾"
            }
            _effects.tryEmit(UiOneShot.Toast(msg))
        } else {
            _effects.tryEmit(UiOneShot.Toast(res.errors.firstOrNull()?.message ?: "Couldn't save check-in."))
        }
    }

    fun deleteCheckin(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.deleteCheckin(st, id, ctx) }

    fun toggleSelfPause() {
        val dirty = linkedSetOf<String>()
        val paused = repo.mutateBook(dirty) { book, _, now ->
            val active = SyncMerge.bookStates(book).firstOrNull()?.settings?.paused == true
            val next = !active
            for (st in SyncMerge.bookStates(book)) {
                st.settings.paused = next
                st.settings.pausedAt = if (next) now else 0L
                PupCore.touchMember(st, now)
                LedgerProgress.addActivity(st, now, st.deviceId, if (next) "paused" else "resumed", "", "")
                SyncMerge.relKey(st).takeIf { it.isNotEmpty() }?.let { dirty.add(it) }
            }
            next
        }
        _effects.tryEmit(UiOneShot.Toast(if (paused) "Paused gently 🌙" else "Welcome back! Resumed 🐾"))
    }

    fun clickPartner(clicks: Int = 1) {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.sendNote(st, "", "🐾", 0, clicks, ctx) }
        if (res.ok) {
            playConfiguredSound(repo.snapshot.value.state.settings.sound.takeIf { it != "off" } ?: "clicker", 1)
            SoundAndHaptics.buzz(app, 1)
        } else {
            _effects.tryEmit(UiOneShot.Toast(res.errors.firstOrNull()?.message ?: "Can't click right now."))
        }
    }

    fun selfClick() {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.selfClick(st, ctx) }
        if (res.ok) {
            playConfiguredSound("clicker", 1)
            SoundAndHaptics.buzz(app, 1)
            if (res.points > 0) _effects.tryEmit(UiOneShot.Toast("🔔 Self-click (−${res.points} pts)"))
        } else {
            _effects.tryEmit(UiOneShot.Toast(res.errors.firstOrNull()?.message ?: "Can't self-click right now."))
        }
    }

    fun sendPraiseNote(text: String, emoji: String, bonusPoints: Int, clicks: Int): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.sendNote(st, text, emoji, bonusPoints, clicks, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check note."
        if (clicks > 0) playConfiguredSound("clicker", 1) else playConfiguredSound("pop", 1)
        closeDialog()
        return null
    }

    fun hideNote(id: String) = repo.mutate(syncDirty = false) { st, _ -> PupCoreFeatures.hideNote(st, id) }
    fun deleteNote(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.deleteNote(st, id, ctx) }

    fun saveLetter(editingId: String?, title: String, body: String, opensAt: String, goalId: String): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.saveLetter(st, editingId, title, body, opensAt, goalId, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check letter."
        _effects.tryEmit(UiOneShot.Toast("Letter sealed 💌"))
        closeDialog()
        return null
    }

    fun openLetter(letter: SealedLetter) {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.openLetter(st, letter.id, ctx) }
        if (res.ok && res.value != null) _dialog.value = PupDialog.LetterReader(res.value)
        else _effects.tryEmit(UiOneShot.Toast(res.reason.ifEmpty { "Still sealed!" }))
    }

    fun deleteLetter(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.deleteLetter(st, id, ctx) }

    // ---- Agreements, Consequences & Goals ----

    fun saveAgreement(editingId: String?, kind: String, title: String, details: String, reviewOn: String, points: Int): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.saveAgreement(st, editingId, kind, title, details, reviewOn, points, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check agreement."
        _effects.tryEmit(UiOneShot.Toast("Agreement saved 📜"))
        closeDialog()
        return null
    }

    fun respondAgreement(id: String, yes: Boolean) {
        val stBefore = repo.snapshot.value.state
        val rel = SyncMerge.relKey(stBefore).ifEmpty { stBefore.deviceId }
        val agr = stBefore.agreements.firstOrNull { it.id == id }
        val res = repo.mutate { st, ctx -> PupCoreFeatures.respondAgreement(st, id, yes, ctx) }
        if (res.ok && agr != null) {
            val v = stBefore.agreements.firstOrNull { it.id == id }?.updatedAt ?: System.currentTimeMillis()
            mesh.opLog.recordConsentVote(rel, id, stBefore.deviceId, v, yes, System.currentTimeMillis())
            mesh.refreshSnapshot()
        }
    }

    fun keepAgreement(id: String) {
        val stBefore = repo.snapshot.value.state
        val rel = SyncMerge.relKey(stBefore).ifEmpty { stBefore.deviceId }
        repo.mutate { st, ctx -> PupCoreFeatures.keepAgreement(st, id, ctx) }
        val now = System.currentTimeMillis()
        mesh.opLog.recordConsentVote(rel, id, stBefore.deviceId, now, true, now)
        mesh.refreshSnapshot()
    }
    fun deleteAgreement(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.deleteAgreement(st, id, ctx) }
    fun setReviewPlan(months: Int) = repo.mutate { st, ctx -> PupCoreFeatures.setReviewPlan(st, months, ctx) }

    fun giveConsequence(agreementId: String, reason: String): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.giveConsequence(st, agreementId, reason, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Could not give consequence."
        _effects.tryEmit(UiOneShot.Toast("Consequence sent ⚖️"))
        closeDialog()
        return null
    }

    fun respondConsequence(id: String, action: String) = repo.mutate { st, ctx -> PupCoreFeatures.respondConsequence(st, id, action, ctx) }
    fun deleteConsequence(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.deleteConsequence(st, id, ctx) }

    fun deductPoints(agreementId: String, points: Int, reason: String): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.deductPoints(st, agreementId, points, reason, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Could not deduct points."
        _effects.tryEmit(UiOneShot.Toast("Deducted ${res.points} pts"))
        closeDialog()
        return null
    }

    fun saveGoal(editingId: String?, title: String, emoji: String, details: String, stages: List<Validation.GoalStageInput>): String? {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.saveGoal(st, editingId, title, emoji, details, stages, ctx) }
        if (!res.ok) return res.errors.firstOrNull()?.message ?: "Check goal."
        _effects.tryEmit(UiOneShot.Toast("Training goal saved 🎯"))
        closeDialog()
        return null
    }

    fun deleteGoal(id: String) = repo.mutate { st, ctx -> PupCoreFeatures.deleteGoal(st, id, ctx) }
    fun markGoalStage(goalId: String) {
        val res = repo.mutate { st, ctx -> PupCoreFeatures.markStage(st, goalId, ctx) }
        if (res.ok) {
            playConfiguredSound("chime", 1)
            _effects.tryEmit(UiOneShot.Toast(if (res.finished) "🏆 Goal reached!" else "Stage completed! +${res.points} pts"))
        } else if (res.reason.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast(res.reason))
    }

    fun undoGoalStage(goalId: String) = repo.mutate { st, ctx -> PupCoreFeatures.undoStage(st, goalId, ctx) }

    // ---- Profile & Settings ----

    fun updateProfile(
        name: String? = null,
        role: String? = null,
        avatar: String? = null,
        collar: String? = null,
        theme: String? = null,
        frame: String? = null,
        badge: String? = null,
        photo: String? = null
    ) {
        repo.mutate(shareProfileAcrossRels = true) { st, ctx ->
            name?.let { st.profile.name = CoreHelpers.cleanText(it, PupLimits.NAME).ifEmpty { "Pup" } }
            role?.let { if (it in PupConstants.ROLES && PupCore.roleChangeBlocked(st).isEmpty()) st.profile.role = it }
            avatar?.let { if (it in PupConstants.ALL_AVATARS) st.profile.avatar = it }
            collar?.let { if (it in PupConstants.COLLARS) st.profile.collar = it }
            theme?.let { if (it in PupConstants.THEMES) st.profile.theme = it }
            frame?.let { if (it in PupConstants.AVATAR_FRAMES) st.profile.frame = it }
            badge?.let { if (it in PupConstants.AVATAR_BADGES) st.profile.badge = it }
            photo?.let { if (it.isEmpty() || Validation.validPhoto(it)) st.profile.photo = it }
            PupCore.touchMember(st, ctx.now)
        }
    }

    fun pickAvatarPhoto(uri: Uri) {
        viewModelScope.launch {
            val dataUrl = withContext(Dispatchers.IO) {
                try {
                    PhotoCrop.toDataUrl(app.contentResolver, uri)
                } catch (e: Exception) {
                    Log.w("PupViewModel", "avatar crop failed: ${e.message}")
                    null
                }
            }
            if (dataUrl != null) updateProfile(photo = dataUrl)
            else _effects.tryEmit(UiOneShot.Toast("Couldn't use that image."))
        }
    }

    fun updateSettings(block: (Settings) -> Unit) {
        val wantNotify = repo.snapshot.value.state.settings.notifications
        val wantLive = repo.snapshot.value.state.settings.live
        repo.mutate(shareProfileAcrossRels = true) { st, ctx ->
            block(st.settings)
            LedgerProgress.pruneActivity(st, ctx.now)
            PupCoreFeatures.pruneNotes(st, ctx.now)
            PupCore.touchMember(st, ctx.now)
        }
        val after = repo.snapshot.value.state.settings
        if ((!wantNotify && after.notifications) || (!wantLive && after.live) || after.checkinReminder) {
            if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                _effects.tryEmit(UiOneShot.RequestNotifications)
            }
        }
    }

    fun testSound() {
        val s = repo.snapshot.value.state.settings
        SoundAndHaptics.playSound(app, if (s.sound == "off") "clicker" else s.sound, s.volume.toFloat())
    }

    private fun playConfiguredSound(kind: String, count: Int) {
        val s = repo.snapshot.value.state.settings
        if (s.sound == "off") return
        SoundAndHaptics.playClickBurst(app, count, kind, s.volume.toFloat())
    }

    fun requestExactAlarmSettings() = _effects.tryEmit(UiOneShot.OpenExactAlarmSettings)

    // ---- Sync & Pairing ----

    fun syncNowWithAll() {
        val st = repo.snapshot.value.state
        val peers = (lanSync.peers() + repo.snapshot.value.book.order).distinct()
        if (peers.isEmpty()) {
            _effects.tryEmit(UiOneShot.Toast("No paired partner yet."))
        } else {
            repo.syncPeersAsync(peers)
            mesh.syncMeshNow(st.deviceId, st.profile.name, st.profile.role)
            viewModelScope.launch(Dispatchers.IO) {
                lanSync.pollCommunityNow()
            }
            _effects.tryEmit(UiOneShot.Toast("Syncing…"))
        }
    }

    fun testRemote(peer: String) {
        if (!lanSync.testRemote(peer)) _effects.tryEmit(UiOneShot.Toast("Enable Stay in Sync Apart first."))
    }

    fun copyConnectionCode(peer: String) {
        val code = lanSync.connectionCode(peer)
        if (code.isNotEmpty()) _effects.tryEmit(UiOneShot.CopyText("Pup Tracker connection code", code, "Connection code copied"))
        else _effects.tryEmit(UiOneShot.Toast("Enable Stay in Sync Apart first."))
    }

    fun pasteConnectionCode(text: String) {
        val res = JSONObject(lanSync.useConnectionCode(text))
        val err = res.optString("error")
        _effects.tryEmit(UiOneShot.Toast(if (err.isNotEmpty()) err else "Partner address updated!"))
        repo.refreshStatus()
    }

    fun unpairPartner(peer: String) = repo.unpairPartner(peer)
    fun setRemoteOn(on: Boolean) { lanSync.setRemoteSync(on); repo.refreshStatus() }
    fun setMyEndpoint(endpoint: String): String {
        val err = lanSync.setMyEndpoint(endpoint)
        repo.refreshStatus()
        return err
    }

    fun setRelays(relaysText: String): String {
        _relayFeedback.value = ""
        val err = lanSync.setRelays(relaysText)
        repo.refreshStatus()
        return err
    }

    fun checkRelays() {
        _relayFeedback.value = "Checking relays…"
        lanSync.checkRelays()
    }

    fun startNearby() {
        val res = JSONObject(lanSync.startNearby(repo.pairInfoJson()))
        val err = res.optString("error")
        if (err.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast(err))
        repo.refreshStatus()
    }

    fun stopNearby() { lanSync.stopNearby(); repo.refreshStatus() }
    fun joinNearby(key: String) {
        val err = lanSync.joinNearby(key, repo.pairInfoJson())
        if (err.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast(err))
        repo.refreshStatus()
    }

    fun startLocalCode(): String? {
        val res = JSONObject(lanSync.startPairing(repo.pairInfoJson()))
        repo.refreshStatus()
        return res.optString("error").takeIf { it.isNotEmpty() }
    }

    fun cancelLocalCode() { lanSync.cancelPairing(); repo.refreshStatus() }
    fun joinLocalCode(host: String, port: Int, code: String) {
        lanSync.joinPairing(host, port, code, repo.pairInfoJson())
        repo.refreshStatus()
    }

    fun createRemoteInvite(endpoint: String): String? {
        val res = JSONObject(lanSync.createInvite(repo.pairInfoJson(), endpoint.ifBlank { null }))
        repo.refreshStatus()
        return res.optString("error").takeIf { it.isNotEmpty() }
    }

    fun shareInviteMessage() {
        val st = uiState.value
        val code = st.sync.remoteInvite
        if (code.isEmpty()) return
        val msg = SyncMerge.buildShareInviteMessage(code, st.state.profile.role, st.state.profile.name, st.sync.relays)
        _effects.tryEmit(UiOneShot.ShareText("Share Pup Tracker Invite", msg))
    }

    fun copyInviteMessage() {
        val st = uiState.value
        val code = st.sync.remoteInvite
        if (code.isEmpty()) return
        val msg = SyncMerge.buildShareInviteMessage(code, st.state.profile.role, st.state.profile.name, st.sync.relays)
        _effects.tryEmit(UiOneShot.CopyText("Pup Tracker Invite", msg, "Invite message copied"))
    }

    fun joinRemoteInvite(text: String): String {
        val err = lanSync.joinInvite(text, repo.pairInfoJson())
        repo.refreshStatus()
        return err
    }

    fun copyRemoteReply() {
        val reply = uiState.value.sync.remoteJoinReply
        if (reply.isEmpty()) return
        _effects.tryEmit(UiOneShot.CopyText("Pup Tracker pairing reply", reply, "Pairing reply copied"))
    }

    fun useInviteReply(text: String): String {
        val err = lanSync.useInviteReply(text)
        repo.refreshStatus()
        return err
    }

    fun cancelRemoteInvite() { lanSync.cancelInvite(); repo.refreshStatus() }
    fun confirmSas(yes: Boolean) { lanSync.confirmRemotePair(yes); repo.refreshStatus() }

    // ---- Clipboard & Shared Intents ----

    fun inspectSharedOrClipboardText(text: String?, fromIntent: Boolean) {
        val raw = text?.trim() ?: return
        if (raw.isEmpty()) return
        if (raw.startsWith("${QrKeyExchange.SCHEME}://${QrKeyExchange.HOST}?")) {
            if (fromIntent) {
                when (val parsed = QrKeyExchange.parseAndVerifyUri(raw, enforceReplayProtection = false)) {
                    is QrKeyExchange.ParseResult.Invalid -> {
                        if (parsed.reason.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast(parsed.reason))
                    }
                    is QrKeyExchange.ParseResult.Valid -> {
                        val inv = parsed.invite
                        if (inv.peerId == mesh.identity.peerId) {
                            _effects.tryEmit(UiOneShot.Toast("That is your own QR code"))
                            return
                        }
                        _clipboardInvite.value = ClipboardInvitePrompt(
                            rawText = raw,
                            senderName = inv.name,
                            senderRole = inv.role,
                            isReply = false,
                            isQrLink = true,
                            peerHint = inv.peerId.take(16),
                            fromExternalIntent = true
                        )
                    }
                }
            }
            return
        }
        if (!fromIntent && raw == lastIgnoredClipboard) return
        if (lanSync.isOwnInvite(raw)) return
        if (lanSync.isReplyToMyInvite(raw)) {
            if (fromIntent) {
                _clipboardInvite.value = ClipboardInvitePrompt(
                    rawText = raw,
                    senderName = "Partner",
                    senderRole = "solo",
                    isReply = true,
                    fromExternalIntent = true
                )
            } else {
                val err = lanSync.useInviteReply(raw)
                if (err.isEmpty()) {
                    _effects.tryEmit(UiOneShot.Toast("Reply loaded — connecting to partner…"))
                    _dialog.value = PupDialog.PairingRemote
                    repo.refreshStatus()
                }
            }
            return
        }
        val hints = SyncMerge.inviteHints(raw) ?: return
        _clipboardInvite.value = ClipboardInvitePrompt(
            rawText = raw,
            senderName = hints.name,
            senderRole = hints.role,
            isReply = false,
            fromExternalIntent = fromIntent
        )
    }

    // ---- Decentralized Mesh & Signed QR Key Exchange ----

    fun createSignedQrPayload(): String = mesh.createSignedQrInvite(repo.snapshot.value.state)

    fun shareQrPayload(uri: String) {
        _effects.tryEmit(UiOneShot.ShareText("Share Pup Tracker QR Link", uri))
    }

    fun copyQrPayload(uri: String) {
        _effects.tryEmit(UiOneShot.CopyText("Pup Tracker QR Link", uri, "QR pairing link copied"))
    }

    fun acceptSignedQrPayload(raw: String): MeshCoordinator.QrAcceptOutcome {
        val res = repo.pairViaSignedQr(raw)
        if (!res.ok) {
            _effects.tryEmit(UiOneShot.Toast(res.error))
        }
        return res
    }

    fun requestPickQrImage() {
        _effects.tryEmit(UiOneShot.PickQrImage)
    }

    fun decodeQrImageFromUri(uri: Uri, onDecoded: (MeshCoordinator.QrAcceptOutcome) -> Unit) {
        viewModelScope.launch {
            val rawText = withContext(Dispatchers.IO) {
                try {
                    app.contentResolver.openInputStream(uri)?.use { stream ->
                        val bmp = android.graphics.BitmapFactory.decodeStream(stream)
                        bmp?.let { QrKeyExchange.decodeQrFromBitmap(it) }
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (rawText.isNullOrBlank()) {
                _effects.tryEmit(UiOneShot.Toast("No Pup Tracker QR code detected in image."))
            } else {
                onDecoded(acceptSignedQrPayload(rawText))
            }
        }
    }

    fun syncMeshAndProbeNat() {
        val st = repo.snapshot.value.state
        mesh.probeNatAndPunch()
        mesh.syncMeshNow(st.deviceId, st.profile.name, st.profile.role)
        _effects.tryEmit(UiOneShot.Toast("Probing NAT & syncing mesh peers…"))
    }

    fun restartMeshTransports() {
        val st = repo.snapshot.value.state
        mesh.startMesh(st.deviceId, st.profile.name, st.profile.role)
    }

    fun setMeshRelayHelper(enabled: Boolean) {
        mesh.setRelayHelperEnabled(enabled)
        val st = repo.snapshot.value.state
        mesh.publishSelfRecord(st.deviceId, st.profile.name, st.profile.role)
    }

    fun setMeshStoreForward(enabled: Boolean) {
        mesh.setStoreForwardEnabled(enabled)
        val st = repo.snapshot.value.state
        mesh.publishSelfRecord(st.deviceId, st.profile.name, st.profile.role)
    }

    fun setAutoCommunityFallback(enabled: Boolean) {
        mesh.setAutoCommunityFallbackEnabled(enabled)
        val st = repo.snapshot.value.state
        mesh.publishSelfRecord(st.deviceId, st.profile.name, st.profile.role)
        repo.refreshStatus()
        if (!enabled) {
            _effects.tryEmit(UiOneShot.Toast("Automatic internet fallback disabled — local & direct P2P only"))
        }
    }

    fun setCommunityRelays(rawText: String): String {
        val err = mesh.setCommunityRelays(rawText)
        if (err.isEmpty()) {
            _communityRelayFeedback.value = "Saved ${mesh.communityRelays.relays.size} wss:// fallback relays."
        }
        return err
    }

    fun resetCommunityRelays() {
        mesh.resetCommunityRelays()
        _communityRelayFeedback.value = "Restored ${mesh.communityRelays.relays.size} default decentralized relays."
    }

    fun testCommunityRelays() {
        _communityRelayFeedback.value = "Probing outbound wss:// relays…"
        viewModelScope.launch(Dispatchers.IO) {
            val probes = mesh.probeCommunityRelays()
            val ok = probes.filter { it.ok }
            val bestMs = ok.minOfOrNull { it.rttMs }
            _communityRelayFeedback.value = if (ok.isNotEmpty()) {
                "${ok.size}/${probes.size} relays reachable (${bestMs} ms)"
            } else {
                val firstErr = probes.firstOrNull { it.error.isNotEmpty() }?.error ?: "unreachable"
                "0/${probes.size} relays reachable ($firstErr)"
            }
        }
    }

    // ---- Private GitHub Updates ----

    fun saveGitHubUpdateSettings(
        repoSlug: String,
        channel: ReleaseChannel,
        interval: UpdateInterval,
        signingPubKeyB64: String,
        newToken: String?
    ) {
        updateManager.updateSettings(repoSlug, channel, interval, signingPubKeyB64, newToken)
        _effects.tryEmit(UiOneShot.Toast("Update preferences saved securely"))
    }

    fun clearGitHubToken() = updateManager.clearSavedToken()
    fun checkForGitHubUpdates() = updateManager.checkForUpdates()
    fun downloadLatestGitHubUpdate() = updateManager.downloadAndVerifyLatest {
        installVerifiedUpdateApk()
    }
    fun requestImportLocalUpdatePackage() = _effects.tryEmit(UiOneShot.ImportUpdatePackage)
    fun importAndVerifyLocalUpdateUri(uri: Uri) = updateManager.importAndVerifyLocalPackage(uri)

    fun installVerifiedUpdateApk() {
        if (updateManager.getVerifiedFile() == null) {
            _effects.tryEmit(UiOneShot.Toast("Download or verify an APK package first."))
            return
        }
        if (!updateManager.canRequestPackageInstalls()) {
            pendingInstallAfterUnknownSources = true
            _effects.tryEmit(UiOneShot.RequestUnknownSourcesPermission)
            return
        }
        val intent = updateManager.buildVerifiedInstallIntent()
        if (intent == null) {
            _effects.tryEmit(UiOneShot.Toast("Verified APK is no longer available."))
            return
        }
        pendingInstallAfterUnknownSources = false
        _effects.tryEmit(UiOneShot.PromptInstallApk(intent))
    }

    fun onUnknownSourcesSettingsReturned() {
        if (!pendingInstallAfterUnknownSources) return
        pendingInstallAfterUnknownSources = false
        if (updateManager.canRequestPackageInstalls()) {
            installVerifiedUpdateApk()
        } else {
            _effects.tryEmit(UiOneShot.Toast("Allow \"Install unknown apps\" in Settings to install updates."))
        }
    }

    fun exportVerifiedUpdateApk() {
        val file = updateManager.getVerifiedFile()
        if (file == null) {
            _effects.tryEmit(UiOneShot.Toast("Download or verify an APK package first."))
            return
        }
        _effects.tryEmit(UiOneShot.ExportVerifiedApk(file.name))
    }

    fun writeVerifiedApkToStream(out: OutputStream): Boolean {
        val file = updateManager.getVerifiedFile() ?: return false
        return try {
            file.inputStream().use { it.copyTo(out) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openGitHubReleaseInBrowser() {
        val raw = updateManager.status.value.availableRelease?.htmlUrl?.trim().orEmpty()
        val parsed = runCatching { java.net.URL(raw) }.getOrNull()
        val url = parsed?.toString()
        val valid = url != null &&
            parsed.protocol.equals("https", ignoreCase = true) &&
            parsed.host.equals("github.com", ignoreCase = true) &&
            parsed.userInfo.isNullOrEmpty() &&
            (parsed.port == -1 || parsed.port == 443)
        if (valid) {
            _effects.tryEmit(UiOneShot.OpenExternalUrl(url))
        } else {
            _effects.tryEmit(UiOneShot.Toast("Check for an available release first."))
        }
    }

    fun acceptClipboardInvite() {
        val prompt = _clipboardInvite.value ?: return
        _clipboardInvite.value = null
        when {
            prompt.isQrLink -> {
                val out = acceptSignedQrPayload(prompt.rawText)
                if (out.ok) openDialog(PupDialog.PairingQr)
            }
            prompt.isReply -> {
                val err = lanSync.useInviteReply(prompt.rawText)
                if (err.isNotEmpty()) {
                    _effects.tryEmit(UiOneShot.Toast(err))
                } else {
                    _effects.tryEmit(UiOneShot.Toast("Reply loaded — connecting to partner…"))
                    openDialog(PupDialog.PairingRemote)
                    repo.refreshStatus()
                }
            }
            else -> {
                val err = joinRemoteInvite(prompt.rawText)
                if (err.isNotEmpty()) _effects.tryEmit(UiOneShot.Toast(err))
                else openDialog(PupDialog.PairingRemote)
            }
        }
    }

    fun dismissClipboardInvite() {
        val cur = _clipboardInvite.value
        if (cur != null && !cur.fromExternalIntent) {
            lastIgnoredClipboard = cur.rawText
        }
        _clipboardInvite.value = null
    }

    // ---- Backups & Reset ----

    fun exportBackup(allBook: Boolean) {
        val (name, json) = repo.buildBackupJson(allBook)
        _effects.tryEmit(UiOneShot.ExportJson(name, json))
    }

    fun requestImportBackup() = _effects.tryEmit(UiOneShot.LaunchImportJson)

    fun importBackupContent(content: String) {
        val (ok, msg) = repo.importBackupJson(content)
        _effects.tryEmit(UiOneShot.Toast(msg))
        if (ok) closeDialog()
    }

    fun resetEverything() {
        repo.resetAllData()
        closeDialog()
    }

    private fun parseSyncStatus(snap: RepoSnapshot): SyncUiStatus {
        val o = try { JSONObject(snap.syncStatusJson) } catch (_: Exception) { return SyncUiStatus() }
        val peersArr = o.optJSONArray("peers") ?: JSONArray()
        val peers = buildList {
            for (i in 0 until peersArr.length()) {
                val p = peersArr.optJSONObject(i) ?: continue
                val rm = p.optJSONObject("remote") ?: JSONObject()
                add(
                    PeerStatusUi(
                        deviceId = p.optString("deviceId"),
                        name = p.optString("name", "Partner"),
                        role = p.optString("role", "solo"),
                        host = p.optString("host"),
                        port = p.optInt("port", 47391),
                        lastSync = p.optLong("lastSync", 0L),
                        lastRoute = rm.optString("lastRoute"),
                        waiting = rm.optBoolean("waiting"),
                        line = rm.optString("line"),
                        peerAddrsCount = rm.optJSONArray("peerAddrs")?.length() ?: 0,
                        peerEndpoint = rm.optString("peerEndpoint"),
                        addressChanged = rm.optBoolean("addressChanged")
                    )
                )
            }
        }
        val rm = o.optJSONObject("remote") ?: JSONObject()
        val relaysArr = rm.optJSONArray("relays") ?: JSONArray()
        val relays = List(relaysArr.length()) { relaysArr.optString(it) }.filter { it.isNotEmpty() }
        val addrsArr = o.optJSONArray("addresses") ?: JSONArray()
        val myAddrs = List(addrsArr.length()) { addrsArr.optString(it) }.filter { it.isNotEmpty() }
        val nb = o.optJSONObject("nearby")
        val foundArr = nb?.optJSONArray("found") ?: JSONArray()
        val found = List(foundArr.length()) { idx ->
            val f = foundArr.optJSONObject(idx)
            NearbyFoundUi(f?.optString("key") ?: "", f?.optString("name") ?: "Partner")
        }.filter { it.key.isNotEmpty() }
        val ri = o.optJSONObject("remoteInvite")
        val rj = o.optJSONObject("remoteJoin")
        val sas = o.optJSONObject("remoteVerify")
        val traceArr = ri?.optJSONArray("trace") ?: rj?.optJSONArray("trace") ?: JSONArray()
        val trace = List(traceArr.length()) { traceArr.optString(it) }
        return SyncUiStatus(
            paired = o.optBoolean("paired"),
            peers = peers,
            maxPeers = o.optInt("maxPeers", 8),
            remoteOn = rm.optBoolean("on"),
            endpoint = rm.optString("endpoint"),
            relays = relays,
            relayState = rm.optString("relayState"),
            exactAlarms = rm.optBoolean("exactAlarms", true),
            background = rm.optBoolean("background"),
            myAddresses = myAddrs,
            localCode = if (o.optBoolean("pairing")) o.optString("code") else "",
            localCodePort = o.optInt("port", 47391),
            localCodeExpiresAt = o.optLong("expiresAt"),
            nearbyHosting = nb != null && nb.has("expiresAt"),
            nearbyExpiresAt = nb?.optLong("expiresAt") ?: 0L,
            nearbyJoining = nb?.optString("joining") ?: "",
            nearbyFound = found,
            remoteInvite = ri?.optString("invite") ?: "",
            remoteInviteExpiresAt = ri?.optLong("expiresAt") ?: 0L,
            remoteInviteHasReply = ri?.optBoolean("hasReply") ?: false,
            remoteJoinReply = rj?.optString("reply") ?: "",
            remoteJoinExpiresAt = rj?.optLong("expiresAt") ?: 0L,
            pairTrace = trace,
            sasNumber = sas?.optString("number") ?: "",
            sasPeerName = sas?.optString("name") ?: "",
            sasPeerRole = sas?.optString("role") ?: "",
            sasNearby = sas?.optBoolean("nearby") ?: false
        )
    }

    override fun onCleared() {
        recorder.stop(keep = false)
        audioPlayer.stop()
        super.onCleared()
    }
}
