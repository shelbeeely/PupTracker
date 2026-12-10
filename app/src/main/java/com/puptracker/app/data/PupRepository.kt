package com.puptracker.app.data

import android.content.Context
import android.content.SharedPreferences
import com.puptracker.app.core.CoreHelpers
import com.puptracker.app.core.DateRecurrence
import com.puptracker.app.core.JsonCodec
import com.puptracker.app.core.LedgerProgress
import com.puptracker.app.core.PartnerAlertPayload
import com.puptracker.app.core.PupBook
import com.puptracker.app.core.PupConstants
import com.puptracker.app.core.PupContext
import com.puptracker.app.core.PupCore
import com.puptracker.app.core.PupCoreFeatures
import com.puptracker.app.core.PupState
import com.puptracker.app.core.QueuedNativeAction
import com.puptracker.app.core.ReminderSpec
import com.puptracker.app.core.SyncMerge
import com.puptracker.app.sync.LanSync
import com.puptracker.app.crdt.OpKind
import com.puptracker.app.mesh.MeshCoordinator
import com.puptracker.app.system.LiveAlerts
import com.puptracker.app.system.LiveService
import com.puptracker.app.system.ReminderScheduler
import com.puptracker.app.system.SoundAndHaptics
import com.puptracker.app.widgets.Widgets
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

data class RepoSnapshot(
    val book: PupBook,
    val activeRelId: String,
    val state: PupState,
    val syncStatusJson: String = "{}",
    val isLiveListening: Boolean = false
) {
    val allStates: List<PupState>
        get() = SyncMerge.bookStates(book)

    val isMultiPartner: Boolean
        get() = book.order.size > 1
}

sealed interface RepoEvent {
    data class Toast(val message: String) : RepoEvent
    data class PlaySound(val kind: String, val count: Int = 1, val buzzPulses: Int = 0) : RepoEvent
    data class SyncEvent(val type: String, val data: JSONObject) : RepoEvent
}

class PupRepository private constructor(context: Context) {
    private val app: Context = context.applicationContext
    private val prefs: SharedPreferences = app.getSharedPreferences("pup_app_state", Context.MODE_PRIVATE)
    private val bookFile = File(app.filesDir, "pup-book.json")
    private val bgExec = Executors.newSingleThreadExecutor()
    private val lock = Any()

    private var book: PupBook
    private var activeRelId: String

    private val _snapshot: MutableStateFlow<RepoSnapshot>
    val snapshot: StateFlow<RepoSnapshot>

    private val _events = MutableSharedFlow<RepoEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<RepoEvent> = _events.asSharedFlow()

    // Cached partner state to detect incoming alerts when merging
    private data class AlertWatermark(
        val latestCheckinId: String = "",
        val pendingReqIds: Set<String> = emptySet(),
        val answeredReqKeys: Set<String> = emptySet(),
        val pendingProofIds: Set<String> = emptySet(),
        val reviewedProofKeys: Set<String> = emptySet(),
        val pendingConsIds: Set<String> = emptySet(),
        val ledgerIds: Set<String> = emptySet(),
        val noteIds: Set<String> = emptySet(),
        val routineIds: Set<String> = emptySet(),
        val sealedLetterIds: Set<String> = emptySet(),
        val agreementKeys: Set<String> = emptySet()
    )

    init {
        val loaded = loadOrInitBook()
        book = loaded.first
        activeRelId = loaded.second
        val snap = buildSnapshotLocked()
        _snapshot = MutableStateFlow(snap)
        snapshot = _snapshot.asStateFlow()
    }

    private fun loadOrInitBook(): Pair<PupBook, String> {
        val now = System.currentTimeMillis()
        val raw = if (bookFile.isFile) {
            try {
                FileInputStream(bookFile).use { it.readBytes().toString(StandardCharsets.UTF_8) }
            } catch (_: Exception) {
                null
            }
        } else null
        val ctx = PupContext(now, "local")
        val res = JsonCodec.loadBook(raw, ctx)
        val b = res.book ?: SyncMerge.newBook(PupCore.createState(now = now))
        val savedRel = prefs.getString("active_rel", "") ?: ""
        val active = when {
            savedRel.isNotEmpty() && b.rels.containsKey(savedRel) -> savedRel
            b.order.isNotEmpty() -> b.order.first()
            else -> ""
        }
        if (!bookFile.isFile) {
            writeBookFile(b)
        }
        return b to active
    }

    private fun writeBookFile(b: PupBook) {
        val json = JsonCodec.serializeBook(b)
        val tmp = File(app.filesDir, "pup-book.json.tmp")
        try {
            FileOutputStream(tmp).use { it.write(json.toByteArray(StandardCharsets.UTF_8)) }
            if (!tmp.renameTo(bookFile)) tmp.delete()
        } catch (_: Exception) {
            tmp.delete()
        }
    }

    private fun activeStateLocked(): PupState {
        return book.rels[activeRelId]
            ?: book.order.firstOrNull()?.let { book.rels[it] }
            ?: book.solo
            ?: PupCore.createState(deviceId = book.deviceId).also { book.solo = it }
    }

    private fun buildSnapshotLocked(): RepoSnapshot {
        val lanSync = SyncHub.lanSync(app)
        return RepoSnapshot(
            book = book.deepCopy(),
            activeRelId = activeRelId,
            state = activeStateLocked().deepCopy(),
            syncStatusJson = lanSync.status(),
            isLiveListening = lanSync.isListening()
        )
    }

    private fun emitSnapshotLocked() {
        _snapshot.value = buildSnapshotLocked()
    }

    fun refreshStatus() {
        synchronized(lock) {
            emitSnapshotLocked()
        }
    }

    fun selectRelationship(relId: String) {
        synchronized(lock) {
            activeRelId = when {
                relId.isNotEmpty() && book.rels.containsKey(relId) -> relId
                book.order.isNotEmpty() -> book.order.first()
                else -> ""
            }
            prefs.edit().putString("active_rel", activeRelId).apply()
            emitSnapshotLocked()
        }
    }

    /** Applies a mutation inside [lock] to the active state (or a specific relId if provided), persists, refreshes widgets/reminders, and optionally triggers sync. */
    fun <T> mutate(
        relId: String? = null,
        syncDirty: Boolean = true,
        shareProfileAcrossRels: Boolean = false,
        block: (PupState, PupContext) -> T
    ): T {
        val dirtyPeers = linkedSetOf<String>()
        val result: T
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val target = if (relId != null && relId.isNotEmpty()) {
                book.rels[relId] ?: activeStateLocked()
            } else {
                activeStateLocked()
            }
            val ctx = PupContext(now, target.deviceId)
            result = block(target, ctx)
            val targetRel = SyncMerge.relKey(target)
            if (syncDirty && targetRel.isNotEmpty()) {
                dirtyPeers.add(targetRel)
                MeshCoordinator.get(app).recordStateMutation(
                    relId = targetRel,
                    authorDeviceId = target.deviceId,
                    kind = if (target.settings.paused) OpKind.PAUSE_SET else OpKind.STATE_CHECKPOINT,
                    entityId = targetRel,
                    payloadCompact = "paused=${target.settings.paused};at=$now;tasks=${target.tasks.size};agreements=${target.agreements.size}",
                    nowMs = now
                )
            }
            if (shareProfileAcrossRels) {
                dirtyPeers.addAll(SyncMerge.shareProfile(book, target, now))
            }
            finalizeAndPersistLocked(now)
        }
        if (dirtyPeers.isNotEmpty()) {
            syncPeersAsync(dirtyPeers)
        }
        return result
    }

    /** Runs [block] over the whole [PupBook] (for cross-relationship edits like check-ins, profile, backup). */
    fun <T> mutateBook(
        dirtyPeersOut: MutableSet<String> = linkedSetOf(),
        block: (PupBook, String, Long) -> T
    ): T {
        val result: T
        var mutatedNow = 0L
        synchronized(lock) {
            val now = System.currentTimeMillis()
            mutatedNow = now
            result = block(book, activeRelId, now)
            if (!book.rels.containsKey(activeRelId)) {
                activeRelId = book.order.firstOrNull() ?: ""
                prefs.edit().putString("active_rel", activeRelId).apply()
            }
            finalizeAndPersistLocked(now)
        }
        if (dirtyPeersOut.isNotEmpty()) {
            val mesh = MeshCoordinator.get(app)
            val snapState = snapshot.value.state
            dirtyPeersOut.forEach { rel ->
                mesh.recordStateMutation(
                    relId = rel,
                    authorDeviceId = snapState.deviceId,
                    kind = if (snapState.settings.paused) OpKind.PAUSE_SET else OpKind.STATE_CHECKPOINT,
                    entityId = rel,
                    payloadCompact = "paused=${snapState.settings.paused};at=$mutatedNow",
                    nowMs = mutatedNow
                )
            }
            syncPeersAsync(dirtyPeersOut)
        }
        return result
    }

    private fun finalizeAndPersistLocked(now: Long) {
        val lan = SyncHub.lanSync(app)
        val mesh = MeshCoordinator.get(app)
        for (st in SyncMerge.bookStates(book)) {
            val ctx = PupContext(now, st.deviceId)
            val rk = SyncMerge.relKey(st)
            if (rk.isNotEmpty()) {
                mesh.opLog.enforcePriorityInvariants(st, rk, now)
            }
            PupCore.processRoutines(st, ctx)
            LedgerProgress.processMissed(st, ctx)
            PupCore.touchMember(st, now)
        }
        writeBookFile(book)
        val active = activeStateLocked()
        pushLiveConfigAndSnapshotsLocked(active, now, lan)
        pushWidgetsLocked(now)
        pushRemindersLocked(now)
        emitSnapshotLocked()
    }

    private fun pushLiveConfigAndSnapshotsLocked(active: PupState, now: Long, lan: LanSync) {
        val s = active.settings
        val partnerName = active.partner?.let { PupCore.memberNameOf(active, it.deviceId) } ?: ""
        LiveAlerts.configure(
            app,
            on = s.live,
            check = s.bgCheck,
            privacy = s.notificationPrivacy,
            sound = s.sound,
            quietEnabled = s.quietEnabled,
            quietStart = s.quietStart,
            quietEnd = s.quietEnd,
            partnerName = partnerName
        )
        for (peer in lan.peers()) {
            val st = book.rels[peer] ?: continue
            val payload = JsonCodec.syncPayloadJson(st, now).toString()
            LiveAlerts.setSnapshot(app, peer, payload)
        }
        LiveService.sync(app)
    }

    private fun pushRemindersLocked(now: Long) {
        val allSpecs = mutableListOf<ReminderSpec>()
        val activeIds = hashSetOf<String>()
        for (st in SyncMerge.bookStates(book)) {
            allSpecs.addAll(SyncMerge.computeReminders(st, now))
            activeIds.addAll(SyncMerge.activeNoticeIds(st))
            if (st.settings.checkinReminder && st.settings.notifications && !st.settings.paused) {
                SyncMerge.checkinReminder(st, now)?.let { activeIds.add(it.id) }
            }
        }
        allSpecs.sortBy { it.at }
        ReminderScheduler.replaceSpecs(app, allSpecs.take(PupConstants.REMINDERS_CAP), activeIds)
    }

    private fun pushWidgetsLocked(now: Long) {
        val active = activeStateLocked()
        val s = active.settings
        val names = s.widgetNames
        val all = SyncMerge.bookStates(book)
        val many = all.size > 1
        val targets = JSONArray()
        for (st in all) {
            if (st.partner != null && PupCoreFeatures.canClick(st).isEmpty()) {
                targets.put(JSONObject().apply {
                    put("id", SyncMerge.relKey(st))
                    put("name", PupCore.memberNameOf(st, st.partner!!.deviceId))
                })
            }
        }
        data class WTask(
            val id: String,
            val title: String,
            val routine: String,
            val due: Long,
            val points: Int,
            val proof: Int,
            val waiting: Int,
            val who: String
        )
        val tasks = mutableListOf<WTask>()
        for (st in all) {
            val me = st.deviceId
            val r = PupCore.roles(st)
            fun add(t: com.puptracker.app.core.PupTask, routine: String) {
                if (r.mode == "owner-pup" && (t.assignee ?: r.pup) != me) return
                val proof = PupCore.needsProof(t) && !PupCore.canSkipProof(st, me)
                val dueMs = DateRecurrence.toMillis(t.due) ?: 0L
                val who = if (many && st.partner != null) PupCore.memberNameOf(st, st.partner!!.deviceId) else ""
                tasks.add(
                    WTask(
                        id = t.id,
                        title = if (names) t.title else if (routine.isNotEmpty()) "Routine step" else "Task",
                        routine = if (names) routine else "",
                        due = dueMs,
                        points = t.points,
                        proof = if (proof) 1 else 0,
                        waiting = if (proof && PupCore.pendingSubmission(st, t.id) != null) 1 else 0,
                        who = who
                    )
                )
            }
            for (t in PupCore.visibleTasks(st).open) add(t, "")
            for (b in PupCore.routineBoard(st, now)) {
                if (b.today) {
                    for (t in b.steps) {
                        if (!b.folded.done.containsKey(t.id) && !b.folded.failed.containsKey(t.id)) {
                            add(t, b.routine.title)
                        }
                    }
                }
            }
        }
        tasks.sortBy { if (it.due > 0L) it.due else Long.MAX_VALUE }
        val tasksJson = JSONArray()
        for (t in tasks.take(8)) {
            tasksJson.put(JSONObject().apply {
                put("id", t.id)
                put("title", t.title)
                put("routine", t.routine)
                put("due", t.due)
                put("points", t.points)
                put("proof", t.proof)
                put("waiting", t.waiting)
                put("who", t.who)
            })
        }
        val data = JSONObject().apply {
            put("v", 1)
            put("sound", s.sound)
            put("volume", s.volume)
            put("names", names)
            put("targets", targets)
            put("tasks", tasksJson)
            put("more", (tasks.size - 8).coerceAtLeast(0))
            put("at", now)
        }
        Widgets.setData(app, data.toString())
    }

    // ---- Sync, Inbox, Reminders & Widgets Bridge ----

    fun onAppResume() {
        val lan = SyncHub.lanSync(app)
        lan.onForeground()
        val st = synchronized(lock) { activeStateLocked() }
        val peers = lan.peers()
        for (peer in peers) {
            lan.ensureLocalIdForPeer(peer, st.deviceId)
        }
        val mesh = MeshCoordinator.get(app)
        mesh.startMesh(st.deviceId, st.profile.name, st.profile.role)
        LiveAlerts.clearPosted(app)
        LiveService.sync(app)
        bgExec.execute {
            processInboxAndQueues(syncIfDirty = true)
            checkMissedAndFetchMedia()
            if ((peers.isNotEmpty() || book.order.isNotEmpty()) && mesh.communityRelays.enabled) {
                mesh.syncMeshNow(st.deviceId, st.profile.name, st.profile.role)
            }
        }
    }

    fun onAppBackground() {
        SyncHub.lanSync(app).onBackground()
        MeshCoordinator.get(app).stopTransports()
    }

    private fun checkMissedAndFetchMedia() {
        val lan = SyncHub.lanSync(app)
        val now = System.currentTimeMillis()
        val dirty = linkedSetOf<String>()
        var missedToast: String? = null
        synchronized(lock) {
            for (st in SyncMerge.bookStates(book)) {
                val ctx = PupContext(now, st.deviceId)
                val m = LedgerProgress.processMissed(st, ctx)
                val r = PupCore.processRoutines(st, ctx)
                if (m.isNotEmpty() || r.changed) {
                    val rel = SyncMerge.relKey(st)
                    if (rel.isNotEmpty()) dirty.add(rel)
                }
                if (m.isNotEmpty()) {
                    val pts = m.sumOf { kotlin.math.abs(it.points) }
                    val x = m.last()
                    val who = if (LedgerProgress.forOf(x) == st.deviceId) "" else "${PupCore.memberNameOf(st, LedgerProgress.forOf(x))} "
                    val title = x.title.removePrefix("⏰ Missed: ").trim()
                    val verb = if (who.isNotEmpty()) "${who}missed" else "Missed"
                    missedToast = if (m.size == 1) {
                        "⏰ $verb: $title" + if (pts > 0) " (−$pts pts)" else ""
                    } else {
                        "⏰ $verb ${m.size} tasks" + if (pts > 0) " (−$pts pts)" else ""
                    }
                }
            }
            if (dirty.isNotEmpty()) {
                finalizeAndPersistLocked(now)
            } else {
                pushRemindersLocked(now)
                emitSnapshotLocked()
            }
        }
        missedToast?.let {
            _events.tryEmit(RepoEvent.PlaySound("chime", buzzPulses = 2))
            _events.tryEmit(RepoEvent.Toast(it))
        }
        if (dirty.isNotEmpty()) syncPeersAsync(dirty)
        fetchMissingProofMedia(silent = true)
    }

    fun processPendingNotificationActionsAndSync(onDone: (() -> Unit)? = null) {
        bgExec.execute {
            try {
                processInboxAndQueues(syncIfDirty = true)
            } finally {
                onDone?.invoke()
            }
        }
    }

    fun processWidgetQueueAndSyncAsync(onDone: (() -> Unit)? = null) {
        bgExec.execute {
            try {
                val lan = SyncHub.lanSync(app)
                val dirty = processInboxAndQueues(syncIfDirty = false)
                if (dirty.isNotEmpty() && lan.isPaired()) {
                    lan.holdLines(20_000L)
                    syncPeersLocked(dirty)
                }
            } finally {
                onDone?.invoke()
            }
        }
    }

    private fun processInboxAndQueues(syncIfDirty: Boolean): Set<String> {
        val lan = SyncHub.lanSync(app)
        val peers = lan.peers()
        val onlyPeer = if (peers.size == 1) peers[0] else null
        val inboxItems = LiveAlerts.takeInbox(app, onlyPeer)
        for (item in inboxItems) {
            try {
                mergeFromPartnerInForeground(item.peer, item.payload, showBanner = true)
            } catch (_: Exception) {
            }
        }

        val pendingRaw = ReminderScheduler.takeActions(app)
        val pendingList = parseQueuedActions(pendingRaw)
        val widgetRaw = Widgets.take(app)
        val dirty = linkedSetOf<String>()
        var pendingApplied = 0
        var widgetCheckinColor = ""
        var widgetCheckinMsg = ""

        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (pendingList.isNotEmpty()) {
                for (st in SyncMerge.bookStates(book)) {
                    val k = SyncMerge.applyNativeActions(st, pendingList, PupContext(now, st.deviceId))
                    if (k > 0) {
                        pendingApplied += k
                        SyncMerge.relKey(st).takeIf { it.isNotEmpty() }?.let { dirty.add(it) }
                    }
                }
            }
            val wArr = try { JSONArray(widgetRaw) } catch (_: Exception) { JSONArray() }
            if (wArr.length() > 0) {
                val clicks = linkedMapOf<String, Int>()
                val done = mutableListOf<Pair<String, Long>>()
                var i = 0
                while (i < wArr.length() && i < 200) {
                    val a = wArr.optJSONObject(i)
                    i++
                    if (a == null) continue
                    when (a.optString("type")) {
                        "click" -> {
                            val peer = a.optString("peer", "")
                            if (peer.isNotEmpty()) clicks[peer] = (clicks[peer] ?: 0) + 1
                        }
                        "complete" -> {
                            val tid = a.optString("taskId", "")
                            val at = a.optLong("at", now).let { if (it in (now - PupConstants.DAY_MS)..now) it else now }
                            if (tid.isNotEmpty()) done.add(tid to at)
                        }
                        "checkin" -> {
                            val color = a.optString("color", "")
                            if (color in PupConstants.CHECKIN_COLORS) {
                                widgetCheckinColor = if (widgetCheckinColor == "red") "red" else color
                            }
                        }
                    }
                }

                val clickSaid = mutableListOf<String>()
                for ((peer, count) in clicks) {
                    val st = book.rels[peer]
                    if (st == null) {
                        clickSaid.add("That partner isn't paired anymore.")
                        continue
                    }
                    val why = PupCoreFeatures.canClick(st)
                    if (why.isNotEmpty()) {
                        clickSaid.add(why)
                        continue
                    }
                    val k = count.coerceAtMost(com.puptracker.app.core.PupLimits.CLICKS)
                    val res = PupCoreFeatures.sendNote(st, "", "🐾", 0, k, PupContext(now, st.deviceId))
                    if (!res.ok) {
                        clickSaid.add(res.errors.firstOrNull()?.message ?: "Couldn't click.")
                    } else {
                        dirty.add(peer)
                        clickSaid.add("🔔 Clicked ${PupCore.memberNameOf(st, st.partner!!.deviceId)}${if (k > 1) " ×$k" else ""}")
                    }
                }
                if (clickSaid.isNotEmpty()) {
                    Widgets.setResult(app, "click", clickSaid.joinToString(" · "))
                }

                val taskTold = mutableListOf<String>()
                for ((tid, at) in done) {
                    val st = SyncMerge.bookStates(book).firstOrNull { x -> x.tasks.any { it.id == tid && !it.deleted } }
                    if (st == null) {
                        taskTold.add("That task is gone.")
                        continue
                    }
                    val t = st.tasks.first { it.id == tid && !it.deleted }
                    val res = PupCore.completeTask(st, tid, PupContext(at, st.deviceId))
                    if (res.ok) {
                        taskTold.add("✓ ${if (st.settings.widgetNames) t.title else "Done"}${if (res.points != 0) " +${res.points} pts" else ""}")
                        SyncMerge.relKey(st).takeIf { it.isNotEmpty() }?.let { dirty.add(it) }
                    } else {
                        taskTold.add(
                            when (res.reason) {
                                "proof" -> "📷 That one needs proof: tap 📷 to hand it in."
                                "missed" -> "That task was missed, so it's locked."
                                "already-done" -> "Already done ✓"
                                else -> "Couldn't finish that task."
                            }
                        )
                    }
                }
                if (taskTold.isNotEmpty()) {
                    Widgets.setResult(app, "task", taskTold.joinToString(" · "))
                }

                if (widgetCheckinColor.isNotEmpty()) {
                    val states = SyncMerge.bookStates(book)
                    var lastErr = ""
                    var anyOk = false
                    for (st in states) {
                        val cr = PupCoreFeatures.addCheckin(st, widgetCheckinColor, 0, emptyList(), "", false, PupContext(now, st.deviceId))
                        if (cr.ok) {
                            anyOk = true
                            SyncMerge.relKey(st).takeIf { it.isNotEmpty() }?.let { dirty.add(it) }
                        } else {
                            lastErr = cr.errors.firstOrNull()?.message ?: "Couldn't check in."
                        }
                    }
                    widgetCheckinMsg = if (!anyOk) lastErr else when (widgetCheckinColor) {
                        "red" -> "🔴 Red sent. Everything is paused for you. Take the time you need 🌙"
                        "yellow" -> "🟡 Yellow sent: time to slow down."
                        else -> "🟢 Green sent. Thanks for checking in 🐾"
                    }
                    Widgets.setResult(app, "checkin", widgetCheckinMsg)
                }
            }

            if (pendingApplied > 0 || dirty.isNotEmpty() || wArr.length() > 0) {
                finalizeAndPersistLocked(now)
            }
        }

        if (pendingApplied > 0) {
            _events.tryEmit(RepoEvent.Toast("Marked $pendingApplied task${if (pendingApplied == 1) "" else "s"} done from a notification 🐾"))
        }
        if (syncIfDirty && dirty.isNotEmpty()) {
            syncPeersAsync(dirty)
        }
        return dirty
    }

    private fun parseQueuedActions(json: String): List<QueuedNativeAction> {
        val out = mutableListOf<QueuedNativeAction>()
        val arr = try { JSONArray(json) } catch (_: Exception) { return out }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = o.optString("type")
            val taskId = o.optString("taskId")
            val at = o.optLong("at", System.currentTimeMillis())
            if (type.isNotEmpty() && taskId.isNotEmpty()) {
                out.add(QueuedNativeAction(type, taskId, at))
            }
        }
        return out
    }

    fun syncPeersAsync(peers: Collection<String> = emptyList()) {
        val targets = peers.toList()
        bgExec.execute { syncPeersLocked(targets) }
    }

    private fun syncPeersLocked(targets: Collection<String>) {
        val lan = SyncHub.lanSync(app)
        val mesh = MeshCoordinator.get(app)
        val (activeSt, payloads) = synchronized(lock) {
            val now = System.currentTimeMillis()
            val cur = activeStateLocked()
            val list = if (targets.isEmpty()) book.order.toList() else targets.distinct()
            val items = list.mapNotNull { pid ->
                book.rels[pid]?.let { st -> pid to JsonCodec.syncPayloadJson(st, now).toString() }
            }
            cur to items
        }
        if (lan.isPaired()) {
            for ((peer, json) in payloads) {
                lan.syncNow(peer, json)
            }
        }
        if (payloads.isNotEmpty()) {
            mesh.syncMeshNow(activeSt.deviceId, activeSt.profile.name, activeSt.profile.role)
        }
    }

    @Throws(Exception::class)
    fun mergeFromPartnerInForeground(peer: String, payloadJson: String, showBanner: Boolean = true): String {
        val v = JsonCodec.validateSyncPayload(payloadJson)
        if (!v.ok || v.data == null) throw IllegalArgumentException(v.errors.firstOrNull() ?: "invalid payload")
        if (v.from != peer) throw IllegalArgumentException("sender mismatch")

        val replyJson: String
        var soundAlert: Pair<String, Int>? = null
        var toastMsg: String? = null
        var shouldFetchMedia = false

        synchronized(lock) {
            val now = System.currentTimeMillis()
            val st = book.rels[peer] ?: throw IllegalStateException("unknown peer")
            val before = captureWatermark(st, now)
            val merged = SyncMerge.mergeShared(st, v.data)
            SyncMerge.applyMerge(st, merged, now)
            finalizeAndPersistLocked(now)
            replyJson = JsonCodec.syncPayloadJson(st, now).toString()

            if (showBanner) {
                val after = captureWatermark(st, now)
                val alert = detectPartnerEvent(st, before, after, now)
                if (alert != null) {
                    toastMsg = alert.first
                    soundAlert = alert.second
                }
            }
            if (st.submissions.any { !it.deleted && it.status == "pending" }) {
                shouldFetchMedia = true
            }
        }
        soundAlert?.let { (kind, count) ->
            _events.tryEmit(RepoEvent.PlaySound(kind, count = count, buzzPulses = if (kind == "clicker") 1 else 0))
        }
        toastMsg?.let { _events.tryEmit(RepoEvent.Toast(it)) }
        if (shouldFetchMedia) fetchMissingProofMedia(silent = true)
        return replyJson
    }

    private fun captureWatermark(st: PupState, now: Long): AlertWatermark {
        val alert = PupCoreFeatures.partnerAlert(st, now)?.id ?: ""
        return AlertWatermark(
            latestCheckinId = alert,
            pendingReqIds = st.requests.filter { !it.deleted && it.to == st.deviceId && it.status == "pending" }.map { it.id }.toHashSet(),
            answeredReqKeys = st.requests.filter { !it.deleted && it.by == st.deviceId && (it.status == "approved" || it.status == "declined") }.map { "${it.id}:${it.status}" }.toHashSet(),
            pendingProofIds = st.submissions.filter { !it.deleted && it.status == "pending" && PupCore.canReviewProof(st, it, st.deviceId) }.map { it.id }.toHashSet(),
            reviewedProofKeys = st.submissions.filter { !it.deleted && it.by == st.deviceId && (it.status == "approved" || it.status == "returned") }.map { "${it.id}:${it.status}" }.toHashSet(),
            pendingConsIds = st.consequences.filter { !it.deleted && it.to == st.deviceId && it.status == "pending" }.map { it.id }.toHashSet(),
            ledgerIds = st.ledger.map { it.id }.toHashSet(),
            noteIds = st.notes.filter { !it.deleted && it.by != st.deviceId }.map { it.id }.toHashSet(),
            routineIds = st.routines.filter { !it.deleted }.map { it.id }.toHashSet(),
            sealedLetterIds = st.letters.filter { !it.deleted && it.to == st.deviceId && it.openedAt == 0L }.map { it.id }.toHashSet(),
            agreementKeys = st.agreements.filter { !it.deleted }.map { "${it.id}:${it.updatedAt}" }.toHashSet()
        )
    }

    private fun detectPartnerEvent(
        st: PupState,
        before: AlertWatermark,
        after: AlertWatermark,
        now: Long
    ): Pair<String, Pair<String, Int>>? {
        val alert = PupCoreFeatures.partnerAlert(st, now)
        if (alert != null && alert.id != before.latestCheckinId) {
            val name = PupCore.memberNameOf(st, alert.by)
            val msg = if (alert.color == "red") "$name called red. Please check in gently." else "$name checked in yellow."
            return msg to ("chime" to 1)
        }
        val newNote = st.notes.filter { !it.deleted && it.by != st.deviceId && it.id !in before.noteIds }.maxByOrNull { it.at }
        if (newNote != null && newNote.clicks > 0) {
            val name = PupCore.memberNameOf(st, newNote.by)
            val pts = if (newNote.points > 0) " (+${newNote.points} pts)" else ""
            val mult = if (newNote.clicks > 1) " ×${newNote.clicks}" else ""
            val txt = if (newNote.text.isNotEmpty()) ": ${newNote.text}" else ""
            return "🔔 $name clicked you$mult$pts$txt" to ("clicker" to newNote.clicks)
        }
        val newHandIn = st.submissions.firstOrNull { !it.deleted && it.id in (after.pendingProofIds - before.pendingProofIds) }
        if (newHandIn != null) {
            return "📸 ${PupCore.memberNameOf(st, newHandIn.by)} handed in: ${newHandIn.title}" to ("chime" to 1)
        }
        val revProof = st.submissions.firstOrNull { !it.deleted && "${it.id}:${it.status}" in (after.reviewedProofKeys - before.reviewedProofKeys) }
        if (revProof != null) {
            val msg = if (revProof.status == "approved") "✅ Approved: ${revProof.title}" else "↩️ Sent back: ${revProof.title}"
            return msg to ("chime" to 1)
        }
        val newReq = st.requests.firstOrNull { !it.deleted && it.id in (after.pendingReqIds - before.pendingReqIds) }
        if (newReq != null) {
            return "🙋 ${PupCore.memberNameOf(st, newReq.by)} asked: ${PupCoreFeatures.requestLabel(newReq)}" to ("chime" to 1)
        }
        val ansReq = st.requests.firstOrNull { !it.deleted && "${it.id}:${it.status}" in (after.answeredReqKeys - before.answeredReqKeys) }
        if (ansReq != null) {
            val verb = if (ansReq.status == "approved") "✅ Approved" else "Declined"
            return "$verb: ${PupCoreFeatures.requestLabel(ansReq)}" to ("chime" to 1)
        }
        val newCons = st.consequences.firstOrNull { !it.deleted && it.id in (after.pendingConsIds - before.pendingConsIds) }
        if (newCons != null) {
            return "⚖️ ${PupCore.memberNameOf(st, newCons.by)} gave you a consequence: ${newCons.title}" to ("chime" to 1)
        }
        val newLetter = st.letters.firstOrNull { !it.deleted && it.id in (after.sealedLetterIds - before.sealedLetterIds) }
        if (newLetter != null) {
            return "💌 ${PupCore.memberNameOf(st, newLetter.by)} sealed a letter for you" to ("chime" to 1)
        }
        if (newNote != null) {
            return "${newNote.emoji} New note from ${PupCore.memberNameOf(st, newNote.by)}" to ("chime" to 1)
        }
        val newAgreement = (after.agreementKeys - before.agreementKeys).firstOrNull()
        if (newAgreement != null) {
            return "📜 Your partner updated an agreement" to ("chime" to 1)
        }
        return null
    }

    fun handleLanSyncEvent(type: String, data: JSONObject) {
        when (type) {
            "syncResult" -> {
                val ok = data.optBoolean("ok")
                val peer = data.optString("peer")
                if (ok && peer.isNotEmpty()) {
                    val payload = data.optString("payload", "")
                    if (payload.isNotEmpty()) {
                        try {
                            mergeFromPartnerInForeground(peer, payload, showBanner = true)
                        } catch (_: Exception) {
                        }
                    }
                } else if (!ok) {
                    val err = data.optString("error")
                    if (err.isNotEmpty()) _events.tryEmit(RepoEvent.Toast(err))
                }
                refreshStatus()
            }
            "pairResult" -> {
                if (data.optBoolean("ok")) {
                    val peerObj = data.optJSONObject("peer")
                    if (peerObj != null) {
                        onPartnerPaired(peerObj)
                    }
                }
                _events.tryEmit(RepoEvent.SyncEvent(type, data))
                refreshStatus()
            }
            else -> {
                _events.tryEmit(RepoEvent.SyncEvent(type, data))
                refreshStatus()
            }
        }
    }

    private fun onPartnerPaired(peerObj: JSONObject) {
        val pid = peerObj.optString("deviceId")
        val pname = CoreHelpers.cleanText(peerObj.optString("name"), com.puptracker.app.core.PupLimits.NAME).ifEmpty { "Partner" }
        val prole = peerObj.optString("role", "solo").takeIf { it in PupConstants.ROLES } ?: "solo"
        if (!PupConstants.ID_RE.matches(pid)) return

        synchronized(lock) {
            val now = System.currentTimeMillis()
            val curRole = activeStateLocked().profile.role
            val st = SyncMerge.addRel(book, pid, curRole, now) ?: return
            val existingPartner = st.partner
            st.partner = com.puptracker.app.core.PartnerInfo(
                deviceId = pid,
                name = pname,
                role = prole,
                pairedAt = existingPartner?.pairedAt?.takeIf { it > 0L } ?: now,
                lock = existingPartner?.lock
            )
            st.members[pid] = com.puptracker.app.core.Member(
                name = pname,
                role = prole,
                updatedAt = now
            )
            PupCore.touchMember(st, now)
            PupCore.settleRoles(st, now)
            activeRelId = pid
            prefs.edit().putString("active_rel", activeRelId).apply()
            finalizeAndPersistLocked(now)
        }
        syncPeersAsync(listOf(pid))
        _events.tryEmit(RepoEvent.PlaySound("chime", buzzPulses = 2))
        _events.tryEmit(RepoEvent.Toast("Paired with $pname! 🐾"))
    }

    fun pairViaSignedQr(rawUri: String): MeshCoordinator.QrAcceptOutcome {
        val mesh = MeshCoordinator.get(app)
        val lan = SyncHub.lanSync(app)
        val outcome = mesh.acceptSignedQrInvite(rawUri)
        if (!outcome.ok) return outcome
        val validRole = outcome.role.takeIf { it in PupConstants.ROLES } ?: "solo"
        if (PupConstants.ID_RE.matches(outcome.deviceId)) {
            var myDevId = ""
            synchronized(lock) {
                val now = System.currentTimeMillis()
                val curRole = activeStateLocked().profile.role
                val st = SyncMerge.addRel(book, outcome.deviceId, curRole, now)
                if (st != null) {
                    myDevId = st.deviceId
                    st.partner = com.puptracker.app.core.PartnerInfo(
                        deviceId = outcome.deviceId,
                        name = outcome.name.ifEmpty { "Partner" },
                        role = validRole,
                        pairedAt = now,
                        lock = st.partner?.lock
                    )
                    st.members[outcome.deviceId] = com.puptracker.app.core.Member(
                        name = outcome.name.ifEmpty { "Partner" },
                        role = validRole,
                        updatedAt = now
                    )
                    PupCore.touchMember(st, now)
                    PupCore.settleRoles(st, now)
                    activeRelId = outcome.deviceId
                    prefs.edit().putString("active_rel", activeRelId).apply()
                    finalizeAndPersistLocked(now)
                }
            }
            val sharedSecret = mesh.deriveSharedSecretForDevice(outcome.deviceId)
            if (sharedSecret != null) {
                try {
                    lan.registerQrPeer(
                        deviceId = outcome.deviceId,
                        name = outcome.name.ifEmpty { "Partner" },
                        role = validRole,
                        sharedKey = sharedSecret,
                        myDeviceId = myDevId
                    )
                } finally {
                    sharedSecret.fill(0)
                }
            }
            syncPeersAsync(listOf(outcome.deviceId))
            bgExec.execute { lan.pollCommunityNow() }
            _events.tryEmit(RepoEvent.PlaySound("chime", buzzPulses = 2))
            _events.tryEmit(RepoEvent.Toast("QR verified for ${outcome.name}! SAS: ${outcome.sasCode}"))
        }
        return outcome
    }

    fun unpairPartner(peer: String) {
        val lan = SyncHub.lanSync(app)
        lan.unpair(peer)
        MeshCoordinator.get(app).removePeerKey(peer)
        LiveAlerts.dropSnapshots(app, lan.peers())
        synchronized(lock) {
            val now = System.currentTimeMillis()
            SyncMerge.removeRel(book, peer, now)
            activeRelId = book.order.firstOrNull() ?: ""
            prefs.edit().putString("active_rel", activeRelId).apply()
            finalizeAndPersistLocked(now)
        }
        LiveService.sync(app)
        _events.tryEmit(RepoEvent.Toast("Unlinked partner."))
    }

    fun pairInfoJson(): String {
        val snap = _snapshot.value
        val st = snap.state
        return JSONObject().apply {
            put("deviceId", st.deviceId)
            put("name", st.profile.name)
            put("role", st.profile.role)
        }.toString()
    }

    fun fetchMissingProofMedia(silent: Boolean = false) {
        val lan = SyncHub.lanSync(app)
        val files = LanSync.proofFiles(app)
        val toFetch = synchronized(lock) {
            val out = mutableListOf<Pair<String, List<String>>>()
            for (peer in lan.peers()) {
                val st = book.rels[peer] ?: continue
                val ids = PupCore.proofMediaIds(st.submissions.filter { !it.deleted })
                    .filter { !files.has(it) }
                    .distinct()
                if (ids.isNotEmpty()) out.add(peer to ids)
            }
            out
        }
        for ((peer, ids) in toFetch) {
            lan.fetchMedia(peer, ids)
        }
        if (!silent && toFetch.isEmpty()) {
            _events.tryEmit(RepoEvent.Toast("All proof photos and recordings are already on this phone."))
        }
    }

    fun pruneUnusedProofMedia() {
        bgExec.execute {
            val keep = synchronized(lock) {
                val now = System.currentTimeMillis()
                val set = hashSetOf<String>()
                for (st in SyncMerge.bookStates(book)) {
                    set.addAll(PupCore.proofKeepIds(st, now))
                }
                set
            }
            LanSync.proofFiles(app).prune(keep, 6L * 3600 * 1000, System.currentTimeMillis())
        }
    }

    // ---- Export & Import Backups ----

    fun buildBackupJson(exportAllBook: Boolean): Pair<String, String> = synchronized(lock) {
        val now = System.currentTimeMillis()
        val dateStr = DateRecurrence.dateKey(now)
        return if (exportAllBook && book.order.size > 1) {
            "pup-tracker-all-$dateStr.json" to JsonCodec.serializeBookBackup(book, now).toString(2)
        } else {
            "pup-tracker-$dateStr.json" to JsonCodec.serializeBackup(activeStateLocked(), now).toString(2)
        }
    }

    fun importBackupJson(content: String): Pair<Boolean, String> {
        val parsed = try { JSONObject(content) } catch (_: Exception) {
            return false to "That file is not valid JSON."
        }
        val fmt = parsed.optString("format", "")
        if (fmt == PupConstants.BOOK_BACKUP_FORMAT) {
            var count = 0
            synchronized(lock) {
                val now = System.currentTimeMillis()
                val relsObj = parsed.optJSONObject("rels")
                val orderArr = parsed.optJSONArray("order") ?: JSONArray()
                val newBook = PupBook(deviceId = book.deviceId)
                for (i in 0 until orderArr.length()) {
                    val pid = orderArr.optString(i, "")
                    val bObj = relsObj?.optJSONObject(pid) ?: continue
                    val res = JsonCodec.parseBackup(bObj.toString(), PupContext(now, newBook.deviceId))
                    if (res.ok && res.data != null && PupConstants.ID_RE.matches(pid)) {
                        val st = PupCore.createState(now = now, deviceId = newBook.deviceId, empty = true)
                        SyncMerge.applyData(st, res.data, now)
                        newBook.rels[pid] = st
                        newBook.order.add(pid)
                        count++
                    }
                }
                parsed.optJSONObject("solo")?.let { sObj ->
                    val res = JsonCodec.parseBackup(sObj.toString(), PupContext(now, newBook.deviceId))
                    if (res.ok && res.data != null && newBook.order.isEmpty()) {
                        val st = PupCore.createState(now = now, deviceId = newBook.deviceId, empty = true)
                        SyncMerge.applyData(st, res.data, now)
                        newBook.solo = st
                        count++
                    }
                }
                if (count == 0) return false to "No valid Pup Tracker data found in this backup."
                book = newBook
                activeRelId = book.order.firstOrNull() ?: ""
                prefs.edit().putString("active_rel", activeRelId).apply()
                finalizeAndPersistLocked(now)
            }
            return true to "Imported backup ($count section${if (count == 1) "" else "s"})."
        }

        val now = System.currentTimeMillis()
        val res = JsonCodec.parseBackup(content, PupContext(now, book.deviceId))
        if (!res.ok || res.data == null) {
            return false to (res.errors.firstOrNull() ?: "That file could not be imported.")
        }
        val dirty = linkedSetOf<String>()
        synchronized(lock) {
            val st = activeStateLocked()
            SyncMerge.applyData(st, res.data, now)
            SyncMerge.relKey(st).takeIf { it.isNotEmpty() }?.let { dirty.add(it) }
            finalizeAndPersistLocked(now)
        }
        if (dirty.isNotEmpty()) syncPeersAsync(dirty)
        return true to "Backup imported successfully! 🐾"
    }

    fun resetAllData() {
        val lan = SyncHub.lanSync(app)
        for (p in lan.peers()) lan.unpair(p)
        LiveAlerts.dropSnapshots(app, null)
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val fresh = PupCore.createState(now = now)
            book = SyncMerge.newBook(fresh)
            activeRelId = ""
            prefs.edit().remove("active_rel").apply()
            finalizeAndPersistLocked(now)
        }
        LiveService.sync(app)
        _events.tryEmit(RepoEvent.Toast("Everything reset cleanly."))
    }

    fun emitSound(kind: String, count: Int = 1, buzzPulses: Int = 0) {
        _events.tryEmit(RepoEvent.PlaySound(kind, count, buzzPulses))
    }

    fun emitToast(message: String) {
        _events.tryEmit(RepoEvent.Toast(message))
    }

    companion object {
        @Volatile
        private var instance: PupRepository? = null

        @Volatile
        private var uiForeground = false

        fun setUiForeground(foreground: Boolean) {
            uiForeground = foreground
        }

        fun isUiForeground(): Boolean = uiForeground

        fun get(context: Context): PupRepository {
            val cur = instance
            if (cur != null) return cur
            return synchronized(this) {
                instance ?: PupRepository(context).also { instance = it }
            }
        }
    }
}

private val PupConstants.REMINDERS_CAP: Int
    get() = com.puptracker.app.core.PupLimits.REMINDERS
