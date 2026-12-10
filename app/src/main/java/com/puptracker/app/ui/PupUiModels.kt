package com.puptracker.app.ui

import androidx.compose.runtime.Immutable
import com.puptracker.app.core.Agreement
import com.puptracker.app.core.Checkin
import com.puptracker.app.core.Consequence
import com.puptracker.app.core.ProofSubmission
import com.puptracker.app.core.PupBook
import com.puptracker.app.core.PupCore
import com.puptracker.app.core.PupRequest
import com.puptracker.app.core.PupReward
import com.puptracker.app.core.PupState
import com.puptracker.app.core.PupTask
import com.puptracker.app.core.Routine
import com.puptracker.app.core.SealedLetter
import com.puptracker.app.core.TrainingGoal
import com.puptracker.app.mesh.MeshDiagnosticsSnapshot
import com.puptracker.app.updates.UpdateUiStatus

@Immutable
data class PeerStatusUi(
    val deviceId: String,
    val name: String,
    val role: String,
    val host: String,
    val port: Int,
    val lastSync: Long,
    val lastRoute: String,
    val waiting: Boolean,
    val line: String,
    val peerAddrsCount: Int,
    val peerEndpoint: String,
    val addressChanged: Boolean
)

@Immutable
data class NearbyFoundUi(val key: String, val name: String)

@Immutable
data class SyncUiStatus(
    val paired: Boolean = false,
    val peers: List<PeerStatusUi> = emptyList(),
    val maxPeers: Int = 8,
    val remoteOn: Boolean = false,
    val endpoint: String = "",
    val relays: List<String> = emptyList(),
    val relayState: String = "",
    val exactAlarms: Boolean = true,
    val background: Boolean = false,
    val myAddresses: List<String> = emptyList(),
    val localCode: String = "",
    val localCodePort: Int = 47391,
    val localCodeExpiresAt: Long = 0L,
    val nearbyHosting: Boolean = false,
    val nearbyExpiresAt: Long = 0L,
    val nearbyJoining: String = "",
    val nearbyFound: List<NearbyFoundUi> = emptyList(),
    val remoteInvite: String = "",
    val remoteInviteExpiresAt: Long = 0L,
    val remoteInviteHasReply: Boolean = false,
    val remoteJoinReply: String = "",
    val remoteJoinExpiresAt: Long = 0L,
    val pairTrace: List<String> = emptyList(),
    val sasNumber: String = "",
    val sasPeerName: String = "",
    val sasPeerRole: String = "",
    val sasNearby: Boolean = false
)

sealed interface PupDialog {
    data class TaskEditor(val editing: PupTask? = null) : PupDialog
    data class RoutineEditor(val editing: Routine? = null) : PupDialog
    data class RewardEditor(val editing: PupReward? = null) : PupDialog
    data class AgreementEditor(val editing: Agreement? = null, val initialKind: String = "rule") : PupDialog
    data class GoalEditor(val editing: TrainingGoal? = null) : PupDialog
    data class LetterEditor(val editing: SealedLetter? = null) : PupDialog
    data class LetterReader(val letter: SealedLetter) : PupDialog
    data object ReviewWizard : PupDialog
    data class RequestComposer(val preselectedReward: PupReward? = null) : PupDialog
    data class PraiseComposer(val click: Boolean = false) : PupDialog
    data object GiveConsequence : PupDialog
    data object DeductPoints : PupDialog
    data class ProofHandIn(val task: PupTask) : PupDialog
    data class ProofReview(val submission: ProofSubmission) : PupDialog
    data object PairingNearby : PupDialog
    data object PairingLocalCode : PupDialog
    data object PairingRemote : PupDialog
    data object PairingQr : PupDialog
    data object MeshDiagnostics : PupDialog
    data object UpdatesManager : PupDialog
    data object ResetConfirm : PupDialog
}

data class ProofDraft(
    val taskId: String = "",
    val photos: List<String> = emptyList(),
    val audioId: String = "",
    val note: String = "",
    val isRecording: Boolean = false,
    val recordingElapsedMs: Long = 0L
)

data class ClipboardInvitePrompt(
    val rawText: String,
    val senderName: String,
    val senderRole: String,
    val isReply: Boolean,
    val isQrLink: Boolean = false,
    val peerHint: String = "",
    val fromExternalIntent: Boolean = false
)

data class PupUiState(
    val book: PupBook = PupBook(deviceId = "d-init"),
    val activeRelId: String = "",
    val state: PupState = PupCore.createState(empty = true),
    val sync: SyncUiStatus = SyncUiStatus(),
    val mesh: MeshDiagnosticsSnapshot = MeshDiagnosticsSnapshot(),
    val updates: UpdateUiStatus = UpdateUiStatus(),
    val isLiveListening: Boolean = false,
    val activeDialog: PupDialog? = null,
    val proofDraft: ProofDraft = ProofDraft(),
    val playingAudioId: String? = null,
    val fullScreenPhotoId: String? = null,
    val relayCheckFeedback: String = "",
    val communityRelayFeedback: String = "",
    val clipboardInvite: ClipboardInvitePrompt? = null,
    val exactAlarmSupported: Boolean = true,
    val exactAlarmsGranted: Boolean = true
)

sealed interface UiOneShot {
    data class Toast(val message: String) : UiOneShot
    data class CopyText(val label: String, val text: String, val toast: String) : UiOneShot
    data class ShareText(val title: String, val text: String) : UiOneShot
    data object RequestCamera : UiOneShot
    data object RequestAudio : UiOneShot
    data object RequestNotifications : UiOneShot
    data object OpenExactAlarmSettings : UiOneShot
    data class ExportJson(val suggestedName: String, val jsonContent: String) : UiOneShot
    data object LaunchImportJson : UiOneShot
    data object PickQrImage : UiOneShot
    data object ImportUpdatePackage : UiOneShot
    data class ExportVerifiedApk(val suggestedName: String) : UiOneShot
    data class OpenExternalUrl(val url: String) : UiOneShot
    data object RequestUnknownSourcesPermission : UiOneShot
    data class PromptInstallApk(val intent: android.content.Intent) : UiOneShot
}

fun roleDisplayLabels(roleNamesKey: String): Pair<String, String> =
    com.puptracker.app.core.PupConstants.ROLE_NAMES[roleNamesKey] ?: ("Organizer" to "Participant")

fun roleTitle(role: String, roleNamesKey: String): String {
    val (org, part) = roleDisplayLabels(roleNamesKey)
    return when (role) {
        "organizer" -> org
        "participant" -> part
        else -> "Solo"
    }
}

fun partnerAlertCheckin(state: PupState, now: Long = System.currentTimeMillis()): Checkin? =
    com.puptracker.app.core.PupCoreFeatures.partnerAlert(state, now)

fun pendingRequestsForMe(state: PupState): List<PupRequest> =
    state.requests.filter { !it.deleted && it.to == state.deviceId && it.status == "pending" }.sortedBy { it.at }

fun pendingConsequencesForMe(state: PupState): List<Consequence> =
    state.consequences.filter { !it.deleted && it.to == state.deviceId && (it.status == "pending" || it.status == "accepted") }.sortedBy { it.at }
