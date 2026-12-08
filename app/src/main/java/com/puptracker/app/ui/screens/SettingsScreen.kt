package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    var pasteConnCode by remember { mutableStateOf("") }
    var checkinTimeDraft by remember(settings.checkinTime) { mutableStateOf(settings.checkinTime) }
    var quietStartDraft by remember(settings.quietStart) { mutableStateOf(settings.quietStart) }
    var quietEndDraft by remember(settings.quietEnd) { mutableStateOf(settings.quietEnd) }
    var relayErr by remember { mutableStateOf("") }

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(key = "pairing_h") {
            SectionHeader("Partners & pairing", "Direct encrypted sync between phones")
        }
        item(key = "pairing_buttons") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { vm.openDialog(PupDialog.PairingNearby) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pair_nearby_button")
                        ) { Text("We're together") }
                        OutlinedButton(
                            onClick = { vm.openDialog(PupDialog.PairingLocalCode) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pair_local_code_button")
                        ) { Text("Wi-Fi code") }
                    }
                    FilledTonalButton(
                        onClick = { vm.openDialog(PupDialog.PairingRemote) },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("pair_remote_button")
                    ) {
                        Text("Far away — Invite link or join")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = { vm.openDialog(PupDialog.PairingQr) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("pair_qr_button")
                        ) { Text("QR Key Exchange") }
                        OutlinedButton(
                            onClick = { vm.openDialog(PupDialog.MeshDiagnostics) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("mesh_diagnostics_button")
                        ) { Text("Mesh Status") }
                    }
                    Text(
                        "Active transport: ${ui.mesh.activeTransport.label} • DHT: ${ui.mesh.dhtRoutingCount} peers • Ledger: ${ui.mesh.ledgerStats.totalOps} signed ops",
                        style = MaterialTheme.typography.labelSmall,
                        color = p.muted
                    )
                }
            }
        }

        items(sync.peers, key = { "peer-${it.deviceId}" }) { peer ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${peer.name} (${roleTitle(peer.role, settings.roleNames)})", style = MaterialTheme.typography.titleMedium, color = p.ink)
                            val meta = buildString {
                                if (peer.lastSync > 0L) append("Synced ${DateRecurrence.fmtWhen(peer.lastSync)}") else append("Not synced yet")
                                if (peer.lastRoute.isNotEmpty()) append(" • via ${peer.lastRoute}")
                                if (peer.line.isNotEmpty()) append(" • ${peer.line}")
                            }
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = p.muted)
                        }
                        TextButton(onClick = { vm.unpairPartner(peer.deviceId) }) {
                            Text("Unlink", color = p.danger)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.syncNowWithAll() }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Sync now") }
                        if (sync.remoteOn) {
                            OutlinedButton(onClick = { vm.testRemote(peer.deviceId) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Test remote") }
                            OutlinedButton(onClick = { vm.copyConnectionCode(peer.deviceId) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Copy code") }
                        }
                    }
                }
            }
        }

        if (sync.paired) {
            item(key = "remote_sync_card") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Stay in sync apart", style = MaterialTheme.typography.titleSmall, color = p.ink)
                                Text("Sync over mobile/internet networks using direct links or self-hosted PupRelay.", style = MaterialTheme.typography.bodySmall, color = p.muted)
                            }
                            Switch(checked = sync.remoteOn, onCheckedChange = { vm.setRemoteOn(it) })
                        }
                        if (sync.remoteOn) {
                            OutlinedTextField(
                                value = pasteConnCode,
                                onValueChange = { pasteConnCode = it },
                                label = { Text("Paste partner's connection code") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    vm.pasteConnectionCode(pasteConnCode)
                                    pasteConnCode = ""
                                },
                                enabled = pasteConnCode.isNotBlank(),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Update partner address") }
                        }
                    }
                }
            }
        }

        item(key = "relays_card") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Custom endpoint & PupRelay addresses", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    OutlinedTextField(
                        value = endpointDraft,
                        onValueChange = { endpointDraft = it },
                        label = { Text("Public address (optional, host:port)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = relaysDraft,
                        onValueChange = { relaysDraft = it },
                        label = { Text("Self-hosted relay addresses (one per line)") },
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
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Save") }
                        OutlinedButton(onClick = { vm.checkRelays() }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                            Text("Check relays")
                        }
                    }
                }
            }
        }

        item(key = "reminders_h") { SectionHeader("Reminders & quiet hours") }
        item(key = "reminders_card") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow("Task reminders", "Local alerts before tasks are due", settings.notifications) { on ->
                        vm.updateSettings { it.notifications = on }
                    }
                    if (ui.exactAlarmSupported && !ui.exactAlarmsGranted) {
                        OutlinedButton(
                            onClick = { vm.requestExactAlarmSettings() },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                        ) { Text("Allow exact alarms in system settings") }
                    }
                    Text("Lead time", style = MaterialTheme.typography.labelMedium, color = p.muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(0 to "At due", 5 to "5m", 15 to "15m", 30 to "30m", 60 to "1h").forEach { (m, lbl) ->
                            FilterChip(
                                selected = settings.leadMinutes == m,
                                onClick = { vm.updateSettings { it.leadMinutes = m } },
                                label = { Text(lbl) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                    ToggleRow("Countdown reminders", "Extra nudges at 60m, 30m, 10m & due", settings.countdown) { on ->
                        vm.updateSettings { it.countdown = on }
                    }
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
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) { Text("Set") }
                        }
                    }
                    ToggleRow("Quiet hours", "Silence notifications during rest", settings.quietEnabled) { on ->
                        vm.updateSettings { it.quietEnabled = on }
                    }
                    if (settings.quietEnabled) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(value = quietStartDraft, onValueChange = { quietStartDraft = it }, label = { Text("Start") }, singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(value = quietEndDraft, onValueChange = { quietEndDraft = it }, label = { Text("End") }, singleLine = true, modifier = Modifier.weight(1f))
                            Button(onClick = {
                                if (DateRecurrence.parseHHMM(quietStartDraft) != null && DateRecurrence.parseHHMM(quietEndDraft) != null) {
                                    vm.updateSettings { it.quietStart = quietStartDraft; it.quietEnd = quietEndDraft }
                                }
                            }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Set") }
                        }
                    }
                }
            }
        }

        item(key = "sound_live_h") { SectionHeader("Sound, live alerts & privacy") }
        item(key = "sound_live_card") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PupConstants.SOUNDS.forEach { snd ->
                            FilterChip(
                                selected = settings.sound == snd,
                                onClick = { vm.updateSettings { it.sound = snd } },
                                label = { Text(snd.replaceFirstChar { it.uppercase() }) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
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
                        OutlinedButton(onClick = { vm.testSound() }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                            Text("Test")
                        }
                    }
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
                    Text("Keep activity history", style = MaterialTheme.typography.labelMedium, color = p.muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("1d", "1w", "1m", "forever", "off").forEach { k ->
                            FilterChip(
                                selected = settings.activityKeep == k,
                                onClick = { vm.updateSettings { it.activityKeep = k } },
                                label = { Text(k) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }
        }

        item(key = "updates_h") { SectionHeader("App distribution & updates", "Optional private GitHub releases • offline sync never requires GitHub") }
        item(key = "updates_card") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "v${ui.updates.currentVersion} (${ui.updates.config.channel.label} • ${ui.updates.config.interval.label})",
                        style = MaterialTheme.typography.titleSmall,
                        color = p.ink
                    )
                    Text(
                        ui.updates.statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted
                    )
                    Button(
                        onClick = { vm.openDialog(PupDialog.UpdatesManager) },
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
                        OutlinedButton(onClick = { vm.exportBackup(allBook = false) }, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("export_backup_button")) {
                            Text("Export backup")
                        }
                        OutlinedButton(onClick = { vm.requestImportBackup() }, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("import_backup_button")) {
                            Text("Import JSON")
                        }
                    }
                    if (ui.book.order.size > 1) {
                        OutlinedButton(onClick = { vm.exportBackup(allBook = true) }, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
                            Text("Export all partners (${ui.book.order.size})")
                        }
                    }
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
    onCheckedChange: (Boolean) -> Unit
) {
    val p = LocalPupPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = p.ink)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.muted)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
