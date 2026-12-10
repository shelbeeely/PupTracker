package com.puptracker.app.ui.dialogs

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.puptracker.app.core.DateRecurrence
import com.puptracker.app.mesh.MeshCoordinator
import com.puptracker.app.mesh.QrKeyExchange
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.theme.LocalPupPalette
import java.util.concurrent.Executors

@Composable
fun PairingQrDialog(
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var pasteText by remember { mutableStateOf("") }
    var scanOutcome by remember { mutableStateOf<MeshCoordinator.QrAcceptOutcome?>(null) }
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraScannerOn by remember { mutableStateOf(false) }

    val cameraPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        cameraScannerOn = granted
    }

    val qrUri = remember(ui.state.deviceId, ui.state.profile.name, ui.state.profile.role, ui.mesh.externalEndpoint) {
        vm.createSignedQrPayload()
    }
    val qrBitmap = remember(qrUri) { QrKeyExchange.generateQrBitmap(qrUri, 560)?.asImageBitmap() }

    FormDialogCard(
        title = "QR Cryptographic Pairing",
        onDismiss = onDismiss
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilterChip(
                selected = tab == 0,
                onClick = { tab = 0; cameraScannerOn = false },
                label = { Text("Show My QR") },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("qr_tab_show")
            )
            FilterChip(
                selected = tab == 1,
                onClick = { tab = 1 },
                label = { Text("Scan / Import") },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("qr_tab_scan")
            )
        }

        if (tab == 0) {
            if (qrBitmap != null) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = Color.White,
                    border = BorderStroke(2.dp, p.accent),
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Image(
                        bitmap = qrBitmap,
                        contentDescription = "Signed Pup Tracker pairing QR code",
                        modifier = Modifier.size(220.dp).padding(12.dp)
                    )
                }
            }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Peer ID: ${ui.mesh.localPeerId.take(24)}…", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = p.ink)
                    Text("Signed ECDSA key exchange • expires in 15 min • no server required", style = MaterialTheme.typography.bodySmall, color = p.muted)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { vm.copyQrPayload(qrUri) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("copy_qr_uri_button")
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy link")
                }
                Button(
                    onClick = { vm.shareQrPayload(qrUri) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("share_qr_uri_button")
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share")
                }
            }
        } else {
            if (cameraScannerOn && cameraGranted) {
                QrCameraPreviewBox(
                    onQrDetected = { raw ->
                        cameraScannerOn = false
                        scanOutcome = vm.acceptSignedQrPayload(raw)
                    }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        if (cameraGranted) cameraScannerOn = !cameraScannerOn
                        else cameraPermLauncher.launch(Manifest.permission.CAMERA)
                    },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("toggle_qr_camera_button")
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (cameraScannerOn) "Stop camera" else "Scan camera")
                }
                OutlinedButton(
                    onClick = { vm.requestPickQrImage() },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pick_qr_image_button")
                ) {
                    Icon(Icons.Rounded.ImageSearch, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("QR image")
                }
            }
            OutlinedTextField(
                value = pasteText,
                onValueChange = { pasteText = it },
                label = { Text("Or paste pupqr1:// link") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().testTag("paste_qr_uri_input")
            )
            Button(
                onClick = { scanOutcome = vm.acceptSignedQrPayload(pasteText) },
                enabled = pasteText.isNotBlank(),
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("verify_qr_uri_button")
            ) {
                Text("Verify & Pair Peer")
            }

            scanOutcome?.let { res ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = p.panelElevated,
                    border = BorderStroke(1.dp, if (res.ok) p.mint else p.danger),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (res.ok) {
                            Text("Verified ${res.name}!", style = MaterialTheme.typography.titleSmall, color = p.mint, fontWeight = FontWeight.Bold)
                            Text("Compare SAS Code: ${res.sasCode}", style = MaterialTheme.typography.headlineSmall, color = p.gold, fontWeight = FontWeight.ExtraBold)
                            Text("PeerId: ${res.peerId.take(22)}…", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = p.muted)
                        } else {
                            Text(res.error, style = MaterialTheme.typography.bodySmall, color = p.danger)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QrCameraPreviewBox(
    onQrDetected: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val analyzerExec = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose { analyzerExec.shutdown() }
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, LocalPupPalette.current.accent),
        modifier = Modifier.fillMaxWidth().height(210.dp)
    ) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                val future = ProcessCameraProvider.getInstance(ctx)
                future.addListener({
                    val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also {
                            it.setAnalyzer(analyzerExec, QrKeyExchange.QrCameraAnalyzer(onQrDetected))
                        }
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
fun MeshDiagnosticsDialog(
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val diag = ui.mesh
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        vm.restartMeshTransports()
    }

    FormDialogCard(
        title = "Decentralized Mesh Diagnostics",
        onDismiss = onDismiss
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = p.panelElevated,
            border = BorderStroke(1.dp, p.line),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Active transport: ${diag.activeTransport.label}", style = MaterialTheme.typography.titleSmall, color = p.mint, fontWeight = FontWeight.Bold)
                Text("PeerId: ${diag.localPeerId.take(28)}…", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = p.ink)
                Text("NAT: ${diag.natStatus.label} • IPv6: ${diag.ipv6AddressesCount}${if (diag.externalEndpoint.isNotEmpty()) " (${diag.externalEndpoint})" else ""}", style = MaterialTheme.typography.bodySmall, color = p.muted)
                val poolLine = when {
                    !diag.autoCommunityFallbackEnabled -> "Community Pool: Disabled (local/P2P only)"
                    diag.communityLatencyMs > 0L -> "Community Pool: ${diag.communityReachableCount}/${diag.communityRelays.size} wss:// relays (${diag.communityLatencyMs} ms)"
                    else -> "Community Pool: ${diag.communityRelays.size} outbound wss:// relays ready"
                }
                Text(poolLine, style = MaterialTheme.typography.bodySmall, color = if (diag.communityReachableCount > 0) p.mint else p.muted)
                Text("Kademlia DHT: ${diag.dhtRoutingCount} routing peers • ${diag.dhtRecordsCount} signed records", style = MaterialTheme.typography.bodySmall, color = p.muted)
                Text("Signed Ledger: ${diag.ledgerStats.totalOps} ops • ${diag.ledgerStats.confirmedAckCount} ACKs • pauses=${diag.ledgerStats.activePauseCount}, withdrawals=${diag.ledgerStats.withdrawnConsentCount}", style = MaterialTheme.typography.bodySmall, color = p.muted)
                if (ui.communityRelayFeedback.isNotEmpty()) {
                    Text(ui.communityRelayFeedback, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = p.mint)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { vm.syncMeshAndProbeNat() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("probe_nat_sync_button")
            ) {
                Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Probe & Sync")
            }
            OutlinedButton(
                onClick = { vm.testCommunityRelays() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("test_community_relays_dialog_button")
            ) {
                Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Test Relays")
            }
        }

        Surface(
            shape = MaterialTheme.shapes.small,
            color = p.panelElevated,
            border = BorderStroke(1.dp, p.line),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Automatic Internet Fallback", style = MaterialTheme.typography.bodyMedium, color = p.ink)
                        Text("Zero-config outbound wss:// relays for dual carrier NATs", style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                    Switch(checked = diag.autoCommunityFallbackEnabled, onCheckedChange = { vm.setAutoCommunityFallback(it) }, modifier = Modifier.testTag("community_fallback_switch"))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Encrypted Store & Forward", style = MaterialTheme.typography.bodyMedium, color = p.ink)
                        Text("Buffer encrypted ops for offline peers (${diag.storeForwardQueuedCount} queued)", style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                    Switch(checked = diag.storeForwardEnabled, onCheckedChange = { vm.setMeshStoreForward(it) }, modifier = Modifier.testTag("store_forward_switch"))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Opt-in Relay Helper", style = MaterialTheme.typography.bodyMedium, color = p.ink)
                        Text("Forward zero-knowledge envelopes when permitted (${diag.storeForwardForwardedCount} forwarded)", style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                    Switch(checked = diag.relayHelperEnabled, onCheckedChange = { vm.setMeshRelayHelper(it) }, modifier = Modifier.testTag("relay_helper_switch"))
                }
            }
        }

        Text("Transport Adapters", style = MaterialTheme.typography.titleSmall, color = p.ink)
        diag.transportStatuses.forEach { tr ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, if (tr.active) p.mint.copy(alpha = 0.6f) else p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${tr.label} ${if (tr.active) "● Active" else if (tr.available) "○ Ready" else "— Unavailable"}", style = MaterialTheme.typography.bodyMedium, color = p.ink)
                        Text("${tr.detail} • peers=${tr.peerCount}", style = MaterialTheme.typography.labelSmall, color = p.muted)
                    }
                    if (tr.permissionMissing != null) {
                        TextButton(
                            onClick = { permLauncher.launch(arrayOf(tr.permissionMissing)) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Grant") }
                    }
                }
            }
        }

        if (diag.discoveredPeers.isNotEmpty()) {
            Text("Discovered Peers (${diag.discoveredPeers.size})", style = MaterialTheme.typography.titleSmall, color = p.ink)
            diag.discoveredPeers.take(6).forEach { peer ->
                Text(
                    "• ${peer.displayName} via ${peer.preferredTransport.label} (${DateRecurrence.fmtWhen(peer.lastSeenMs)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted
                )
            }
        }

        if (diag.recentAcks.isNotEmpty()) {
            Text("Recent Delivery ACKs", style = MaterialTheme.typography.titleSmall, color = p.ink)
            diag.recentAcks.take(5).forEach { ack ->
                Text(
                    "✓ ${ack.opId.take(18)}… via ${ack.transport} (${DateRecurrence.fmtWhen(ack.ackedAtMs)})",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = p.mint
                )
            }
        }
    }
}
