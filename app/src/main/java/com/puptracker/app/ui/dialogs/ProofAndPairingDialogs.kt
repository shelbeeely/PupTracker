package com.puptracker.app.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.puptracker.app.core.*
import com.puptracker.app.sync.LanSync
import com.puptracker.app.ui.ClipboardInvitePrompt
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.components.decodeFileBitmap
import com.puptracker.app.ui.roleTitle
import com.puptracker.app.ui.theme.LocalPupPalette
import java.util.Locale

@Composable
fun ProofHandInDialog(
    task: PupTask,
    ui: PupUiState,
    vm: PupViewModel,
    onPickPhoto: () -> Unit,
    onToggleRecord: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val context = LocalContext.current
    val draft = ui.proofDraft
    val needPhotos = task.proof?.photos ?: 0
    val needVoice = task.proof?.voice == true
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = "Hand in proof",
        onDismiss = onDismiss
    ) {
        Text(task.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
        val reqText = buildString {
            if (needPhotos > 0) append("Needs $needPhotos photo${if (needPhotos == 1) "" else "s"}")
            if (needPhotos > 0 && needVoice) append(" • ")
            if (needVoice) append("Needs a voice note")
            if (needPhotos == 0 && !needVoice) append("Attach a photo, voice note, or message")
        }
        Text(reqText, style = MaterialTheme.typography.bodySmall, color = p.accent)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onPickPhoto,
                enabled = draft.photos.size < PupLimits.PROOF_PHOTOS_MAX,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pick_proof_photo")
            ) {
                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Gallery (${draft.photos.size}/${PupLimits.PROOF_PHOTOS_MAX})")
            }
            OutlinedButton(
                onClick = { vm.requestCameraForProof() },
                enabled = draft.photos.size < PupLimits.PROOF_PHOTOS_MAX,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("camera_proof_photo")
            ) {
                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Camera")
            }
        }

        if (draft.photos.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            ) {
                draft.photos.forEach { photoId ->
                    val bmp = remember(photoId) { decodeFileBitmap(LanSync.proofFiles(context).file(photoId)) }
                    Box(modifier = Modifier.size(92.dp)) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = p.panelElevated,
                            border = BorderStroke(1.dp, p.line),
                            modifier = Modifier.fillMaxSize().clickable { vm.showFullPhoto(photoId) }
                        ) {
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp,
                                    contentDescription = "Proof photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = p.muted)
                                }
                            }
                        }
                        IconButton(
                            onClick = { vm.removeProofPhoto(photoId) },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(p.bgBottom.copy(alpha = 0.8f))
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Remove photo", tint = p.ink, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        Surface(
            shape = MaterialTheme.shapes.small,
            color = p.panelElevated,
            border = BorderStroke(1.dp, p.line),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onToggleRecord,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (draft.isRecording) p.checkinRed else p.accent,
                        contentColor = if (draft.isRecording) p.ink else p.accentInk
                    ),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("record_voice_button")
                ) {
                    Icon(
                        if (draft.isRecording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (draft.isRecording) {
                            val sec = (draft.recordingElapsedMs / 1000L).toInt()
                            String.format(Locale.US, "Stop (%d:%02d)", sec / 60, sec % 60)
                        } else if (draft.audioId.isNotEmpty()) {
                            "Re-record"
                        } else {
                            "Record voice"
                        }
                    )
                }
                if (!draft.isRecording && draft.audioId.isNotEmpty()) {
                    val playing = ui.playingAudioId == draft.audioId
                    OutlinedButton(
                        onClick = { vm.togglePlayAudio(draft.audioId) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(if (playing) "Stop" else "Play")
                    }
                    IconButton(onClick = { vm.removeProofAudio() }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete voice note", tint = p.danger)
                    }
                }
            }
        }

        OutlinedTextField(
            value = draft.note,
            onValueChange = { vm.updateProofNote(it); errorMsg = null },
            label = { Text("Note (optional)") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth()
        )

        if (errorMsg != null) Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                Text("Cancel")
            }
            Button(
                onClick = { errorMsg = vm.submitProofDraft() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("submit_proof_button")
            ) {
                Text("Hand in")
            }
        }
    }
}

@Composable
fun ProofReviewDialog(
    sub: ProofSubmission,
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val context = LocalContext.current
    val st = ui.state
    val who = PupCore.memberNameOf(st, sub.by)
    var reply by remember(sub.id) { mutableStateOf("") }

    FormDialogCard(
        title = "Review proof",
        onDismiss = onDismiss
    ) {
        Text(sub.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
        Text("From $who • ${DateRecurrence.fmtWhen(sub.at)}", style = MaterialTheme.typography.bodySmall, color = p.muted)

        if (sub.note.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("“${sub.note}”", style = MaterialTheme.typography.bodyMedium, color = p.ink, modifier = Modifier.padding(12.dp))
            }
        }

        if (sub.photos.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            ) {
                sub.photos.forEach { photoId ->
                    val bmp = remember(photoId) { decodeFileBitmap(LanSync.proofFiles(context).file(photoId)) }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = p.panelElevated,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.size(116.dp).clickable { vm.showFullPhoto(photoId) }
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Submitted proof photo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(8.dp)) {
                                Text("Syncing photo…", style = MaterialTheme.typography.labelSmall, color = p.muted)
                            }
                        }
                    }
                }
            }
        }

        if (sub.audio.isNotEmpty()) {
            val playing = ui.playingAudioId == sub.audio
            OutlinedButton(
                onClick = { vm.togglePlayAudio(sub.audio) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (playing) "Stop voice note" else "Play voice note")
            }
        }

        OutlinedTextField(
            value = reply,
            onValueChange = { if (it.length <= PupLimits.PROOF_NOTE) reply = it },
            label = { Text("Reply (optional)") },
            maxLines = 2,
            modifier = Modifier.fillMaxWidth()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { vm.reviewProof(sub.id, approve = false, reply = reply) },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("send_back_proof_button")
            ) {
                Text("Send back", color = p.danger)
            }
            Button(
                onClick = { vm.reviewProof(sub.id, approve = true, reply = reply) },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("approve_proof_button")
            ) {
                Text("Approve")
            }
        }
    }
}

@Composable
fun FullScreenPhotoDialog(
    photoId: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val bmp = remember(photoId) { decodeFileBitmap(LanSync.proofFiles(context).file(photoId)) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .clickable { onDismiss() }
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = "Full screen proof photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(16.dp)
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(20.dp).size(48.dp)
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close photo", tint = Color.White)
            }
        }
    }
}

@Composable
fun PairingNearbyDialog(
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val sync = ui.sync
    LaunchedEffect(Unit) { vm.startNearby() }

    FormDialogCard(
        title = "Pair nearby (same Wi-Fi)",
        onDismiss = { vm.stopNearby(); onDismiss() }
    ) {
        Text(
            if (sync.nearbyHosting) "Looking for partner on this Wi-Fi network… Have them open “We're together” too."
            else "Starting nearby discovery…",
            style = MaterialTheme.typography.bodyMedium,
            color = p.muted
        )
        if (sync.nearbyFound.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = p.accent)
                Text("Scanning Wi-Fi…", style = MaterialTheme.typography.bodySmall, color = p.ink)
            }
        } else {
            Text("Tap your partner's phone:", style = MaterialTheme.typography.titleSmall, color = p.ink)
            sync.nearbyFound.forEach { found ->
                val joining = sync.nearbyJoining == found.key
                Button(
                    onClick = { vm.joinNearby(found.key) },
                    enabled = !joining,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(if (joining) "Connecting to ${found.name}…" else "Connect with ${found.name}")
                }
            }
        }
        OutlinedButton(
            onClick = { vm.stopNearby(); onDismiss() },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) { Text("Cancel") }
    }
}

@Composable
fun PairingLocalCodeDialog(
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val sync = ui.sync
    var host by remember { mutableStateOf("") }
    var portText by remember(sync.localCodePort) { mutableStateOf(sync.localCodePort.toString()) }
    var code by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }

    FormDialogCard(
        title = "Pair by Wi-Fi code",
        onDismiss = { vm.cancelLocalCode(); onDismiss() }
    ) {
        if (sync.localCode.isEmpty()) {
            Button(
                onClick = { err = vm.startLocalCode() ?: "" },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) { Text("Show my code & address") }
        } else {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, p.accent),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Code: ${sync.localCode}", style = MaterialTheme.typography.headlineSmall, color = p.gold, fontWeight = FontWeight.Bold)
                    Text("Port: ${sync.localCodePort}", style = MaterialTheme.typography.bodySmall, color = p.muted)
                    if (sync.myAddresses.isNotEmpty()) {
                        Text("Your IP(s): ${sync.myAddresses.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = p.ink)
                    }
                }
            }
        }

        HorizontalDivider(color = p.line)
        Text("Or enter partner's IP, port & code", style = MaterialTheme.typography.titleSmall, color = p.ink)
        OutlinedTextField(
            value = host,
            onValueChange = { host = it },
            label = { Text("Partner IP address") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = portText,
                onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
                label = { Text("Port") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.filter { ch -> ch.isDigit() }.take(6) },
                label = { Text("6-digit code") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        if (err.isNotEmpty()) Text(err, style = MaterialTheme.typography.bodySmall, color = p.danger)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { vm.cancelLocalCode(); onDismiss() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Close") }
            Button(
                onClick = {
                    val prt = portText.toIntOrNull() ?: 47391
                    vm.joinLocalCode(host.trim(), prt, code.trim())
                },
                enabled = host.isNotBlank() && code.trim().length == 6,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Join") }
        }
    }
}

@Composable
fun PairingRemoteDialog(
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val sync = ui.sync
    var tab by remember(sync.remoteInvite, sync.remoteJoinReply) {
        mutableIntStateOf(if (sync.remoteJoinReply.isNotEmpty() && sync.remoteInvite.isEmpty()) 1 else 0)
    }
    var customEndpoint by remember(sync.endpoint) { mutableStateOf(sync.endpoint) }
    var pasteReply by remember { mutableStateOf("") }
    var pasteInvite by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf("") }

    FormDialogCard(
        title = "Far-away pairing",
        onDismiss = onDismiss
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilterChip(
                selected = tab == 0,
                onClick = { tab = 0; errorMsg = "" },
                label = { Text("Create invite") },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = tab == 1,
                onClick = { tab = 1; errorMsg = "" },
                label = { Text("Join invite") },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            )
        }

        if (tab == 0) {
            if (sync.remoteInvite.isEmpty()) {
                var showHostOverride by remember { mutableStateOf(sync.endpoint.isNotEmpty()) }
                Text(
                    "Creates an encrypted invite link. On IPv4 carrier-NAT networks without IPv6, QR Exchange works with zero setup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted
                )
                Button(
                    onClick = { errorMsg = vm.createRemoteInvite(if (showHostOverride) customEndpoint.trim() else "") ?: "" },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("create_remote_invite_button")
                ) { Text("Create invite link") }
                TextButton(
                    onClick = { showHostOverride = !showHostOverride },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("toggle_remote_host_override_button")
                ) {
                    Text(if (showHostOverride) "Hide custom address" else "Advanced: custom host:port")
                }
                if (showHostOverride) {
                    OutlinedTextField(
                        value = customEndpoint,
                        onValueChange = { customEndpoint = it },
                        label = { Text("Optional host:port override") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = p.panelElevated,
                    border = BorderStroke(1.dp, p.accent),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Invite ready", style = MaterialTheme.typography.titleSmall, color = p.mint)
                        Text(sync.remoteInvite, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = p.muted, maxLines = 3)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.shareInviteMessage() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Share") }
                    OutlinedButton(
                        onClick = { vm.copyInviteMessage() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Copy") }
                }
                OutlinedTextField(
                    value = pasteReply,
                    onValueChange = { pasteReply = it; errorMsg = "" },
                    label = { Text("Paste partner's reply code (optional)") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.cancelRemoteInvite() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Cancel invite") }
                    Button(
                        onClick = { errorMsg = vm.useInviteReply(pasteReply) },
                        enabled = pasteReply.isNotBlank(),
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Connect") }
                }
            }
        } else {
            OutlinedTextField(
                value = pasteInvite,
                onValueChange = { pasteInvite = it; errorMsg = "" },
                label = { Text("Paste partner's invite text or link") },
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { errorMsg = vm.joinRemoteInvite(pasteInvite) },
                enabled = pasteInvite.isNotBlank(),
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) { Text("Join partner") }

            if (sync.remoteJoinReply.isNotEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = p.panelElevated,
                    border = BorderStroke(1.dp, p.gold),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Send this reply back to your partner if needed:", style = MaterialTheme.typography.titleSmall, color = p.gold)
                        Text(sync.remoteJoinReply, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = p.ink, maxLines = 3)
                        OutlinedButton(
                            onClick = { vm.copyRemoteReply() },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                        ) { Text("Copy reply") }
                    }
                }
            }
        }

        if (sync.pairTrace.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.bgBottom.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    sync.pairTrace.takeLast(5).forEach { line ->
                        Text(line, style = MaterialTheme.typography.labelSmall, color = p.muted)
                    }
                }
            }
        }

        if (errorMsg.isNotEmpty()) Text(errorMsg, style = MaterialTheme.typography.bodySmall, color = p.danger)
    }
}

@Composable
fun SasVerifyDialog(
    ui: PupUiState,
    vm: PupViewModel
) {
    val p = LocalPupPalette.current
    val sync = ui.sync
    val roleLabel = roleTitle(sync.sasPeerRole, ui.state.settings.roleNames)
    AlertDialog(
        onDismissRequest = {},
        containerColor = p.panel,
        titleContentColor = p.ink,
        textContentColor = p.ink,
        title = { Text("Compare numbers", fontWeight = FontWeight.Bold) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Does ${sync.sasPeerName.ifEmpty { "your partner" }} ($roleLabel)'s phone show this exact number?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.muted
                )
                Text(
                    sync.sasNumber,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = p.gold,
                    letterSpacing = 4.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { vm.confirmSas(true) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("sas_confirm_button")
            ) { Text("Numbers match") }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { vm.confirmSas(false) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) { Text("No match", color = p.danger) }
        }
    )
}

@Composable
fun ClipboardInviteDialog(
    prompt: ClipboardInvitePrompt,
    roleNamesKey: String,
    vm: PupViewModel
) {
    val p = LocalPupPalette.current
    val roleLabel = roleTitle(prompt.senderRole, roleNamesKey)
    val title = when {
        prompt.isQrLink -> "Pair via QR link?"
        prompt.isReply -> "Connect partner reply?"
        else -> "Pup Tracker invite detected"
    }
    val body = when {
        prompt.isQrLink -> {
            val who = prompt.senderName.ifEmpty { "a partner" }
            val hint = if (prompt.peerHint.isNotEmpty()) " (Peer ${prompt.peerHint}…)" else ""
            "Verify and pair with $who ($roleLabel)$hint from this link?"
        }
        prompt.isReply -> "Load pairing reply received from an external link and connect?"
        else -> {
            val who = prompt.senderName.ifEmpty { "a partner" }
            val src = if (prompt.fromExternalIntent) "opened link" else "your clipboard"
            "Join pairing invite from $who ($roleLabel) found in $src?"
        }
    }
    AlertDialog(
        onDismissRequest = { vm.dismissClipboardInvite() },
        containerColor = p.panel,
        titleContentColor = p.ink,
        textContentColor = p.muted,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = { Text(body) },
        confirmButton = {
            Button(
                onClick = { vm.acceptClipboardInvite() },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("accept_clipboard_invite")
            ) { Text(if (prompt.isQrLink) "Pair peer" else "Join invite") }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { vm.dismissClipboardInvite() },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) { Text("Not now") }
        }
    )
}
