package com.puptracker.app.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.puptracker.app.core.DateRecurrence
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.updates.ReleaseChannel
import com.puptracker.app.updates.UpdateInterval

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdatesManagerDialog(
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val upd = ui.updates
    val cfg = upd.config

    var repoDraft by remember(cfg.repoSlug) { mutableStateOf(cfg.repoSlug) }
    var channelDraft by remember(cfg.channel) { mutableStateOf(cfg.channel) }
    var intervalDraft by remember(cfg.interval) { mutableStateOf(cfg.interval) }
    var tokenDraft by remember { mutableStateOf("") }
    var signingPubDraft by remember(cfg.signingPubKeyB64) { mutableStateOf(cfg.signingPubKeyB64) }

    FormDialogCard(
        title = "Private GitHub Updates",
        onDismiss = onDismiss
    ) {
        Text(
            "Current version: ${upd.currentVersion} (build ${upd.currentVersionCode}) • Offline local data & keys remain preserved across updates.",
            style = MaterialTheme.typography.bodySmall,
            color = p.muted
        )

        OutlinedTextField(
            value = repoDraft,
            onValueChange = { repoDraft = it },
            label = { Text("Private GitHub repository (owner/repo)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("github_repo_input")
        )

        if (cfg.bundledTokenPresent) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, p.mint.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth().testTag("bundled_pat_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = "Bundled token active", tint = p.mint, modifier = Modifier.size(18.dp))
                    Text(
                        "Bundled build-time GitHub PAT active (no manual token needed).",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.ink
                    )
                }
            }
        }

        OutlinedTextField(
            value = tokenDraft,
            onValueChange = { tokenDraft = it },
            label = {
                Text(
                    when {
                        cfg.hasLocalTokenOverride -> "Local token override in Keystore (leave blank to keep)"
                        cfg.bundledTokenPresent -> "Optional local token override (leave blank for bundled)"
                        else -> "GitHub Fine-Grained PAT (Contents: Read-only)"
                    }
                )
            },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("github_token_input")
        )

        if (cfg.hasLocalTokenOverride) {
            TextButton(
                onClick = { vm.clearGitHubToken() },
                modifier = Modifier.align(Alignment.End).defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Clear local token override", color = p.danger)
            }
        }

        OutlinedTextField(
            value = signingPubDraft,
            onValueChange = { signingPubDraft = it },
            label = { Text("Release signing ECDSA public key (Base64 SPKI, optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("github_signing_key_input")
        )

        Text("Release channel", style = MaterialTheme.typography.labelMedium, color = p.muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ReleaseChannel.entries.forEach { ch ->
                FilterChip(
                    selected = channelDraft == ch,
                    onClick = { channelDraft = ch },
                    label = { Text(ch.label) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        Text("Automatic check interval", style = MaterialTheme.typography.labelMedium, color = p.muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            UpdateInterval.entries.forEach { iv ->
                FilterChip(
                    selected = intervalDraft == iv,
                    onClick = { intervalDraft = iv },
                    label = { Text(iv.label) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    vm.saveGitHubUpdateSettings(
                        repoSlug = repoDraft,
                        channel = channelDraft,
                        interval = intervalDraft,
                        signingPubKeyB64 = signingPubDraft,
                        newToken = tokenDraft.takeIf { it.isNotBlank() }
                    )
                    tokenDraft = ""
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("save_update_settings_button")
            ) { Text("Save") }
            Button(
                onClick = {
                    vm.saveGitHubUpdateSettings(
                        repoSlug = repoDraft,
                        channel = channelDraft,
                        interval = intervalDraft,
                        signingPubKeyB64 = signingPubDraft,
                        newToken = tokenDraft.takeIf { it.isNotBlank() }
                    )
                    tokenDraft = ""
                    vm.checkForGitHubUpdates()
                },
                enabled = !upd.busy,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("check_updates_button")
            ) { Text(if (upd.busy) "Checking…" else "Check now") }
        }

        if (upd.busy) {
            LinearProgressIndicator(
                progress = { upd.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
        }

        Surface(
            shape = MaterialTheme.shapes.small,
            color = p.panelElevated,
            border = BorderStroke(1.dp, if (upd.errorText.isNotEmpty()) p.danger else p.line),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(upd.statusText, style = MaterialTheme.typography.bodyMedium, color = p.ink, fontWeight = FontWeight.SemiBold)
                if (cfg.lastCheckedAtMs > 0L) {
                    Text("Last checked: ${DateRecurrence.fmtWhen(cfg.lastCheckedAtMs)}", style = MaterialTheme.typography.labelSmall, color = p.muted)
                }
                if (upd.errorText.isNotEmpty()) {
                    Text(upd.errorText, style = MaterialTheme.typography.bodySmall, color = p.danger)
                }
            }
        }

        upd.availableRelease?.let { rel ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, p.accent),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${rel.name} (${rel.tagName})", style = MaterialTheme.typography.titleSmall, color = p.gold, fontWeight = FontWeight.Bold)
                    if (rel.body.isNotBlank()) {
                        Text(rel.body.take(400), style = MaterialTheme.typography.bodySmall, color = p.ink)
                    }
                    upd.manifest?.let { man ->
                        Text(
                            "Multi-platform artifacts: " + man.artifacts.joinToString(" • ") { "${it.platform.id}: ${it.fileName}" },
                            style = MaterialTheme.typography.labelSmall,
                            color = p.muted
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { vm.downloadLatestGitHubUpdate() },
                            enabled = !upd.busy,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("download_verify_apk_button")
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download & Install")
                        }
                        OutlinedButton(
                            onClick = { vm.openGitHubReleaseInBrowser() },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("open_release_browser_button")
                        ) {
                            Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("GitHub Page")
                        }
                    }
                }
            }
        }

        upd.verification?.let { ver ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, if (ver.allVerified) p.mint else p.danger),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (ver.allVerified) "Verification Passed" else "Verification Blocked",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (ver.allVerified) p.mint else p.danger,
                        fontWeight = FontWeight.Bold
                    )
                    Text("• SHA-256: ${if (ver.checksumPassed) "OK" else "FAIL"} (${ver.sha256Actual.take(16)}…)", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = p.ink)
                    if (ver.signatureChecked) {
                        Text("• ECDSA Manifest Sig: ${if (ver.signaturePassed) "OK" else "FAIL"}", style = MaterialTheme.typography.labelSmall, color = p.ink)
                    }
                    Text("• APK Signing Cert: ${if (ver.packageCertPassed) "Matches installed app" else "Mismatch"}", style = MaterialTheme.typography.labelSmall, color = p.ink)
                    if (ver.allVerified) {
                        Button(
                            onClick = { vm.installVerifiedUpdateApk() },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("install_verified_apk_button")
                        ) {
                            Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Install update")
                        }
                        OutlinedButton(
                            onClick = { vm.exportVerifiedUpdateApk() },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("save_verified_apk_button")
                        ) {
                            Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save verified APK to device")
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { vm.requestImportLocalUpdatePackage() },
            enabled = !upd.busy,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).testTag("import_local_apk_button")
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Manually import & verify local APK")
        }
    }
}
