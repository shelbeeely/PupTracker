package com.puptracker.app.ui.dialogs

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.puptracker.app.ui.PupDialog
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel

@Composable
fun PupDialogHost(
    ui: PupUiState,
    vm: PupViewModel,
    onPickProofPhoto: () -> Unit
) {
    val context = LocalContext.current
    when (val dlg = ui.activeDialog) {
        is PupDialog.TaskEditor -> TaskEditorDialog(dlg.editing, vm) { vm.closeDialog() }
        is PupDialog.RoutineEditor -> RoutineEditorDialog(dlg.editing, vm) { vm.closeDialog() }
        is PupDialog.RewardEditor -> RewardEditorDialog(dlg.editing, vm) { vm.closeDialog() }
        is PupDialog.AgreementEditor -> AgreementEditorDialog(dlg.editing, dlg.initialKind, ui.state.deviceId, vm) { vm.closeDialog() }
        is PupDialog.GoalEditor -> GoalEditorDialog(dlg.editing, vm) { vm.closeDialog() }
        is PupDialog.LetterEditor -> LetterEditorDialog(dlg.editing, ui.state, vm) { vm.closeDialog() }
        is PupDialog.LetterReader -> LetterReaderDialog(dlg.letter, ui.state) { vm.closeDialog() }
        PupDialog.ReviewWizard -> ReviewWizardDialog(ui.state, vm) { vm.closeDialog() }
        is PupDialog.RequestComposer -> RequestComposerDialog(dlg.preselectedReward, ui.state, vm) { vm.closeDialog() }
        is PupDialog.PraiseComposer -> PraiseComposerDialog(dlg.click, ui.state, vm) { vm.closeDialog() }
        PupDialog.GiveConsequence -> GiveConsequenceDialog(ui.state, vm) { vm.closeDialog() }
        PupDialog.DeductPoints -> DeductPointsDialog(ui.state, vm) { vm.closeDialog() }
        PupDialog.ResetConfirm -> ResetConfirmDialog(ui, vm) { vm.closeDialog() }
        is PupDialog.ProofHandIn -> ProofHandInDialog(
            task = dlg.task,
            ui = ui,
            vm = vm,
            onPickPhoto = onPickProofPhoto,
            onToggleRecord = {
                val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                vm.toggleRecordProofAudio(hasMic)
            },
            onDismiss = { vm.closeDialog() }
        )
        is PupDialog.ProofReview -> ProofReviewDialog(dlg.submission, ui, vm) { vm.closeDialog() }
        PupDialog.PairingNearby -> PairingNearbyDialog(ui, vm) { vm.closeDialog() }
        PupDialog.PairingLocalCode -> PairingLocalCodeDialog(ui, vm) { vm.closeDialog() }
        PupDialog.PairingRemote -> PairingRemoteDialog(ui, vm) { vm.closeDialog() }
        PupDialog.PairingQr -> PairingQrDialog(ui, vm) { vm.closeDialog() }
        PupDialog.MeshDiagnostics -> MeshDiagnosticsDialog(ui, vm) { vm.closeDialog() }
        PupDialog.UpdatesManager -> UpdatesManagerDialog(ui, vm) { vm.closeDialog() }
        null -> Unit
    }

    ui.fullScreenPhotoId?.let { photoId ->
        FullScreenPhotoDialog(photoId = photoId) { vm.showFullPhoto(null) }
    }
    if (ui.sync.sasNumber.isNotEmpty()) {
        SasVerifyDialog(ui = ui, vm = vm)
    }
    ui.clipboardInvite?.let { prompt ->
        ClipboardInviteDialog(prompt = prompt, roleNamesKey = ui.state.settings.roleNames, vm = vm)
    }
}
