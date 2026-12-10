package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.puptracker.app.core.DateRecurrence
import com.puptracker.app.core.PupConstants
import com.puptracker.app.ui.PupDialog
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.components.SectionHeader
import com.puptracker.app.ui.roleTitle
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.PupType

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    ui: PupUiState,
    vm: PupViewModel,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val st = ui.state
    val settings = st.settings
    val sync = ui.sync

    var endpointDraft by remember(sync.endpoint) { mutableStateOf(sync.endpoint) }
    var relaysDraft by remember(sync.relays) { mutableStateOf(sync.relays.joinToString("\n")) }
    var communityRelaysDraft by remember(ui.mesh.communityRelays) { mutableStateOf(ui.mesh.communityRelays.joinToString("\n")) }
    var pasteConnCode by remember { mutableStateOf("") }
    var checkinTimeDraft by remember(settings.checkinTime) { mutableStateOf(settings.checkinTime) }
    var quietStartDraft by remember(settings.quietStart) { mutableStateOf(settings.quietStart) }
    var quietEndDraft by remember(settings.quietEnd) { mutableStateOf(settings.quietEnd) }
    var relayErr by remember { mutableStateOf("") }
    var communityErr by remember { mutableStateOf("") }
    var showAdvancedRelays by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(key = "pairing_h") {
            SectionHeader("Partners & pairing", "Direct encrypted peer-to-peer sync")
        }
        item(key = "pairing_group") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { vm.openDialog(PupDialog.PairingNearby) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pair_nearby_button")
                            ) { Text("We're together") }
                            OutlinedButton(
                                onClick = { vm.openDialog(PupDialog.PairingLocalCode) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pair_local_code_button")
                            ) { Text("Wi-Fi code") }
                        }
                        FilledTonalButton(
                            onClick = { vm.openDialog(PupDialog.PairingRemote) },
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("pair_remote_button")
                        ) {
                            Text("Far away — Invite link or join")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(
                                onClick = { vm.openDialog(PupDialog.PairingQr) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pair_qr_button")
                            ) {
                                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("QR Exchange")
                            }
                            OutlinedButton(
                                onClick = { vm.openDialog(PupDialog.MeshDiagnostics) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("mesh_diagnostics_button")
                            ) {
                                Icon(Icons.Rounded.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Mesh Status")
                            }
                        }
                    }
                    HorizontalDivider(color = p.line)
                    Text(
                        "${ui.mesh.activeTransport.label} · IPv6 ${ui.mesh.ipv6AddressesCount} · Relays ${ui.mesh.communityReachableCount}/${ui.mesh.communityRelays.size} · ${ui.mesh.ledgerStats.totalOps} ops",
                        style = PupType.monoSmall,
                        color = p.muted,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        if (sync.peers.isNotEmpty()) {
            item(key = "peers_list") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        sync.peers.forEachIndexed { idx, peer ->
                            if (idx > 0) HorizontalDivider(color = p.line)
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${peer.name} (${roleTitle(peer.role, settings.roleNames)})", style = MaterialTheme.typography.titleSmall, color = p.ink)
                                        val meta = buildString {
                                            if (peer.lastSync > 0L) append("Synced ${DateRecurrence.fmtWhen(peer.lastSync)}") else append("Not synced yet")
                                            if (peer.lastRoute.isNotEmpty()) append(" · via ${peer.lastRoute}")
                                            if (peer.line.isNotEmpty()) append(" · ${peer.line}")
                                        }
                                        Text(meta, style = MaterialTheme.typography.bodySmall, color = p.muted)
                                    }
                                    TextButton(onClick = { vm.unpairPartner(peer.deviceId) }) {
                                        Text("Unlink", color = p.danger)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { vm.syncNowWithAll() }, shape = MaterialTheme.shapes.small, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) { Text("Sync now") }
                                    if (sync.remoteOn) {
                                        OutlinedButton(onClick = { vm.testRemote(peer.deviceId) }, shape = MaterialTheme.shapes.small, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) { Text("Test remote") }
                                        OutlinedButton(onClick = { vm.copyConnectionCode(peer.deviceId) }, shape = MaterialTheme.shapes.small, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) { Text("Copy code") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "network_h") { SectionHeader("Network & relays", "Zero-config encrypted sync across Wi-Fi, IPv6, and decentralized relays") }
        item(key = "network_group") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ToggleRow(
                            title = "Automatic internet fallback",
                            subtitle = "Zero-setup encrypted sync behind strict carrier NATs via public decentralized relays when direct P2P isn't reachable",
                            checked = ui.mesh.autoCommunityFallbackEnabled,
                            switchTag = "auto_community_fallback_switch"
                        ) { vm.setAutoCommunityFallback(it) }
                        if (ui.mesh.autoCommunityFallbackEnabled) {
                            val poolSummary = when {
                                ui.communityRelayFeedback.isNotEmpty() -> ui.communityRelayFeedback
                                ui.mesh.communityLatencyMs > 0L -> "${ui.mesh.communityReachableCount}/${ui.mesh.communityRelays.size} wss:// relays reachable (${ui.mesh.communityLatencyMs} ms)"
                                else -> "${ui.mesh.communityRelays.size} outbound wss:// relays ready"
                            }
                            Text(
                                poolSummary,
                                style = PupType.monoSmall,
                                color = if (ui.mesh.communityReachableCount > 0) p.mint else p.muted
                            )
                        }
                        HorizontalDivider(color = p.line)
                        ToggleRow(
                            title = "Act as a relay device",
                            subtitle = "Forward zero-knowledge encrypted envelopes between peers (${ui.mesh.storeForwardForwardedCount} forwarded)",
                            checked = ui.mesh.relayHelperEnabled,
                            switchTag = "settings_relay_helper_switch"
                        ) { vm.setMeshRelayHelper(it) }
                        ToggleRow(
                            title = "Encrypted store & forward",
                            subtitle = "Hold encrypted messages locally until offline peers reconnect (${ui.mesh.storeForwardQueuedCount} queued)",
                            checked = ui.mesh.storeForwardEnabled,
                            switchTag = "settings_store_forward_switch"
                        ) { vm.setMeshStoreForward(it) }
                        if (sync.paired) {
                            HorizontalDivider(color = p.line)
                            ToggleRow(
                                title = "Stay in sync apart",
                                subtitle = "Sync over mobile and remote networks automatically via direct P2P, peer relays, or community fallback",
                                checked = sync.remoteOn,
                                switchTag = "settings_remote_sync_switch"
                            ) { vm.setRemoteOn(it) }
                        }
                    }

                    HorizontalDivider(color = p.line)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Advanced relay & connection options", style = MaterialTheme.typography.labelLarge, color = p.ink)
                            Text("Custom community relays, connection codes, or manual endpoints", style = MaterialTheme.typography.bodySmall, color = p.muted)
                        }
                        TextButton(
                            onClick = { showAdvancedRelays = !showAdvancedRelays },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("toggle_advanced_relays_button")
                        ) {
                            Text(if (showAdvancedRelays) "Hide" else "Configure")
                        }
                    }

                    if (showAdvancedRelays) {
                        HorizontalDivider(color = p.line)
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = communityRelaysDraft,
                                onValueChange = { communityRelaysDraft = it; communityErr = "" },
                                label = { Text("Community fallback relays (wss://, one per line)") },
                                minLines = 2,
                                maxLines = 5,
                                modifier = Modifier.fillMaxWidth().testTag("community_relays_input")
                            )
                            if (communityErr.isNotEmpty()) Text(communityErr, style = MaterialTheme.typography.bodySmall, color = p.danger)
                            if (ui.communityRelayFeedback.isNotEmpty()) Text(ui.communityRelayFeedback, style = PupType.monoSmall, color = p.mint)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = { communityErr = vm.setCommunityRelays(communityRelaysDraft) },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("save_community_relays_button")
                                ) { Text("Save") }
                                OutlinedButton(
                                    onClick = { vm.testCommunityRelays() },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("test_community_relays_button")
                                ) { Text("Test") }
                                OutlinedButton(
                                    onClick = { vm.resetCommunityRelays() },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("reset_community_relays_button")
                                ) { Text("Defaults") }
                            }

                            if (sync.paired && sync.remoteOn) {
                                HorizontalDivider(color = p.line)
                                OutlinedTextField(
                                    value = pasteConnCode,
                                    onValueChange = { pasteConnCode = it },
                                    label = { Text("Paste partner's connection code") },
                                    modifier = Modifier.fillMaxWidth().testTag("paste_connection_code_input")
                                )
                                Button(
                                    onClick = {
                                        vm.pasteConnectionCode(pasteConnCode)
                                        pasteConnCode = ""
                                    },
                                    enabled = pasteConnCode.isNotBlank(),
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("update_partner_address_button")
                                ) { Text("Update partner address") }
                            }

                            HorizontalDivider(color = p.line)
                            OutlinedTextField(
                                value = endpointDraft,
                                onValueChange = { endpointDraft = it },
                                label = { Text("Public address override (optional, host:port)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = relaysDraft,
                                onValueChange = { relaysDraft = it },
                                label = { Text("Custom private relay endpoints (optional, one per line)") },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (relayErr.isNotEmpty()) Text(relayErr, style = MaterialTheme.typography.bodySmall, color = p.danger)
                            if (ui.relayCheckFeedback.isNotEmpty()) Text(ui.relayCheckFeedback, style = MaterialTheme.typography.bodySmall, color = p.mint)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        val e1 = vm.setMyEndpoint(endpointDraft)
                                        val e2 = vm.setRelays(relaysDraft)
                                        relayErr = e1.ifEmpty { e2 }
                                    },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("Save") }
                                OutlinedButton(
                                    onClick = { vm.checkRelays() },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("Check custom") }
                            }
                        }
                    }
                }
            }
        }

        item(key = "reminders_h") { SectionHeader("Reminders & quiet hours") }
        item(key = "reminders_group") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ToggleRow("Task reminders", "Local alerts before tasks are due", settings.notifications) { on ->
                            vm.updateSettings { it.notifications = on }
                        }
                        if (ui.exactAlarmSupported && !ui.exactAlarmsGranted) {
                            OutlinedButton(
                                onClick = { vm.requestExactAlarmSettings() },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
                            ) { Text("Allow exact alarms in system settings") }
                        }
                        Text("Lead time", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(0 to "At due", 5 to "5m", 15 to "15m", 30 to "30m", 60 to "1h").forEach { (m, lbl) ->
                                FilterChip(
                                    selected = settings.leadMinutes == m,
                                    onClick = { vm.updateSettings { it.leadMinutes = m } },
                                    label = { Text(lbl) },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = p.line)
                    Box(modifier = Modifier.padding(14.dp)) {
                        ToggleRow("Countdown reminders", "Extra nudges at 60m, 30m, 10m & due", settings.countdown) { on ->
                            vm.updateSettings { it.countdown = on }
                        }
                    }
                    HorizontalDivider(color = p.line)
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToggleRow("Daily check-in reminder", "Gentle daily reminder at ${settings.checkinTime}", settings.checkinReminder) { on ->
                            vm.updateSettings { it.checkinReminder = on }
                        }
                        if (settings.checkinReminder) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = checkinTimeDraft,
                                    onValueChange = { checkinTimeDraft = it },
                                    label = { Text("Time (HH:MM)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = { if (DateRecurrence.parseHHMM(checkinTimeDraft) != null) vm.updateSettings { it.checkinTime = checkinTimeDraft } },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("Set") }
                            }
                        }
                    }
                    HorizontalDivider(color = p.line)
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToggleRow("Quiet hours", "Silence notifications during rest", settings.quietEnabled) { on ->
                            vm.updateSettings { it.quietEnabled = on }
                        }
                        if (settings.quietEnabled) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(value = quietStartDraft, onValueChange = { quietStartDraft = it }, label = { Text("Start") }, singleLine = true, modifier = Modifier.weight(1f))
                                OutlinedTextField(value = quietEndDraft, onValueChange = { quietEndDraft = it }, label = { Text("End") }, singleLine = true, modifier = Modifier.weight(1f))
                                Button(
                                    onClick = {
                                        if (DateRecurrence.parseHHMM(quietStartDraft) != null && DateRecurrence.parseHHMM(quietEndDraft) != null) {
                                            vm.updateSettings { it.quietStart = quietStartDraft; it.quietEnd = quietEndDraft }
                                        }
                                    },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) { Text("Set") }
                            }
                        }
                    }
                }
            }
        }

        item(key = "sound_live_h") { SectionHeader("Sound, live alerts & privacy") }
        item(key = "sound_live_group") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PupConstants.SOUNDS.forEach { snd ->
                                FilterChip(
                                    selected = settings.sound == snd,
                                    onClick = { vm.updateSettings { it.sound = snd } },
                                    label = { Text(snd.replaceFirstChar { it.uppercase() }) },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Volume", style = MaterialTheme.typography.bodySmall, color = p.muted)
                            Slider(
                                value = settings.volume.toFloat(),
                                onValueChange = { v -> vm.updateSettings { it.volume = v.toDouble() } },
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = { vm.testSound() }, shape = MaterialTheme.shapes.small, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) {
                                Text("Test")
                            }
                        }
                    }
                    HorizontalDivider(color = p.line)
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ToggleRow("Live notifications", "Listen for partner updates while app is closed", settings.live) { on ->
                            vm.updateSettings { it.live = on }
                        }
                        ToggleRow("Periodic background checks", "Check relay mailbox roughly every 30 min when Live is off", settings.bgCheck) { on ->
                            vm.updateSettings { it.bgCheck = on }
                        }
                        ToggleRow("Detailed notification text", "Show task titles & messages in notifications", settings.notificationPrivacy == "detailed") { on ->
                            vm.updateSettings { it.notificationPrivacy = if (on) "detailed" else "generic" }
                        }
                        ToggleRow("Show task names on home widgets", "Disable for extra lockscreen/homescreen discretion", settings.widgetNames) { on ->
                            vm.updateSettings { it.widgetNames = on }
                        }
                    }
                    HorizontalDivider(color = p.line)
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Keep activity history", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("1d", "1w", "1m", "forever", "off").forEach { k ->
                                FilterChip(
                                    selected = settings.activityKeep == k,
                                    onClick = { vm.updateSettings { it.activityKeep = k } },
                                    label = { Text(k) },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "updates_h") { SectionHeader("App distribution & updates", "Private GitHub releases · offline sync never requires GitHub") }
        item(key = "updates_card") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "v${ui.updates.currentVersion} (${ui.updates.config.channel.label} · ${ui.updates.config.interval.label})",
                        style = PupType.monoMedium,
                        color = p.ink
                    )
                    Text(
                        ui.updates.statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted
                    )
                    Button(
                        onClick = { vm.openDialog(PupDialog.UpdatesManager) },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("open_updates_button")
                    ) { Text("Configure GitHub Updates & Releases") }
                }
            }
        }

        item(key = "backups_h") { SectionHeader("Backups & reset") }
        item(key = "backups_card") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { vm.exportBackup(allBook = false) }, shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("export_backup_button")) {
                            Text("Export backup")
                        }
                        OutlinedButton(onClick = { vm.requestImportBackup() }, shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("import_backup_button")) {
                            Text("Import JSON")
                        }
                    }
                    if (ui.book.order.size > 1) {
                        OutlinedButton(onClick = { vm.exportBackup(allBook = true) }, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)) {
                            Text("Export all partners (${ui.book.order.size})")
                        }
                    }
                    HorizontalDivider(color = p.line, modifier = Modifier.padding(vertical = 4.dp))
                    TextButton(
                        onClick = { vm.openDialog(PupDialog.ResetConfirm) },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("reset_all_button")
                    ) {
                        Text("Reset everything on this device", color = p.danger)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    switchTag: String = "",
    onCheckedChange: (Boolean) -> Unit
) {
    val p = LocalPupPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = p.ink)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.muted)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (switchTag.isNotEmpty()) Modifier.testTag(switchTag) else Modifier
        )
    }
}
