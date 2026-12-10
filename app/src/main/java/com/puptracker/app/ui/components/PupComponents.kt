package com.puptracker.app.ui.components

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puptracker.app.core.*
import com.puptracker.app.ui.SyncUiStatus
import com.puptracker.app.ui.roleTitle
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.PupType
import com.puptracker.app.ui.theme.checkinColor
import com.puptracker.app.ui.theme.collarColor
import java.io.File

fun decodeDataUrlBitmap(dataUrl: String): ImageBitmap? {
    val idx = dataUrl.indexOf("base64,")
    if (idx < 0) return null
    return try {
        val bytes = Base64.decode(dataUrl.substring(idx + 7), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

fun decodeFileBitmap(file: File?): ImageBitmap? {
    if (file == null || !file.isFile) return null
    return try {
        BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

@Composable
fun PupAvatar(
    look: AvatarLook,
    size: Dp = 56.dp,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val tint = collarColor(look.color)
    val bmp = remember(look.photo) { decodeDataUrlBitmap(look.photo) }
    val borderWidth = if (look.frame == "plain") 1.dp else 2.dp
    val borderColor = if (look.frame == "plain") p.line else tint

    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(p.panelElevated)
                .border(borderWidth, borderColor, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = "Profile photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(CircleShape)
                )
            } else {
                Text(look.emoji, fontSize = (size.value * 0.44f).sp)
            }
            if (look.frame == "collar") {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(size * 0.14f)
                        .background(tint.copy(alpha = 0.9f))
                )
            }
        }
        if (look.badge.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.34f)
                    .clip(CircleShape)
                    .background(p.panel)
                    .border(1.dp, p.line, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(look.badge, fontSize = (size.value * 0.19f).sp)
            }
        }
    }
}

@Composable
fun RelationshipSwitcher(
    states: List<PupState>,
    activeRelId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (states.size <= 1) return
    val p = LocalPupPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        states.forEach { st ->
            val pid = SyncMerge.relKey(st)
            val selected = pid == activeRelId
            val name = st.partner?.let { PupCore.memberNameOf(st, it.deviceId) } ?: "Solo"
            val look = st.partner?.let { PupCore.avatarLookFromMember(st.members[it.deviceId], it.role) }
                ?: PupCore.avatarLook(st.profile)
            val dotTint = collarColor(look.color)
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (selected) p.panelElevated else Color.Transparent,
                border = BorderStroke(1.dp, if (selected) p.accent else p.line),
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .clickable { onSelect(pid) }
                    .testTag("rel_chip_$pid")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotTint))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) p.ink else p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun StatusPill(
    sync: SyncUiStatus,
    activePartnerName: String,
    isPaired: Boolean,
    isLiveListening: Boolean,
    onSyncNow: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val p = LocalPupPalette.current
    val label = when {
        !isPaired -> "Local only"
        isLiveListening -> "Live · $activePartnerName"
        sync.peers.any { it.line == "online" } -> "Online · $activePartnerName"
        else -> "Paired · $activePartnerName"
    }
    val dotColor = when {
        !isPaired -> p.muted
        isLiveListening || sync.peers.any { it.line == "online" } -> p.mint
        else -> p.gold
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clickable { if (isPaired) onSyncNow() else onOpenSettings() }
            .testTag("sync_status_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = p.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isPaired) {
                Icon(
                    imageVector = Icons.Rounded.Sync,
                    contentDescription = "Sync now",
                    tint = p.muted,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
fun PauseBanner(onResume: () -> Unit) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.small,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(p.accent))
            Row(
                modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = p.accent, modifier = Modifier.size(18.dp))
                Text(
                    "Break active — reminders paused gently.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = p.ink,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onResume,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("resume_pause_button")
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Resume")
                }
            }
        }
    }
}

@Composable
fun PartnerAlertBanner(alert: Checkin, partnerName: String) {
    val p = LocalPupPalette.current
    val isRed = alert.color == "red"
    val tone = if (isRed) p.checkinRed else p.checkinYellow
    Surface(
        shape = MaterialTheme.shapes.small,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(modifier = Modifier.width(4.dp).fillMaxHeight().background(tone))
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (isRed) "$partnerName called red" else "$partnerName checked in yellow",
                    style = MaterialTheme.typography.titleSmall,
                    color = p.ink
                )
                val desc = buildString {
                    append(if (isRed) "Pause expectations and check in gently." else "Going gently right now.")
                    if (alert.note.isNotEmpty() && !alert.`private`) append(" — “${alert.note}”")
                }
                Text(desc, style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        }
    }
}

@Composable
fun HeroProgressCard(
    state: PupState,
    summary: ProgressSummary,
    pendingProofsCount: Int,
    pendingRequestsCount: Int,
    onTogglePause: () -> Unit,
    onJumpProofs: () -> Unit,
    onJumpRewards: () -> Unit
) {
    val p = LocalPupPalette.current
    val roleLabel = roleTitle(state.profile.role, state.settings.roleNames)
    val look = PupCore.avatarLook(state.profile)
    val r = PupCore.roles(state)
    val pointsOwnerText = if (r.mode == "owner-pup" && r.pup != null && r.pup != state.deviceId) {
        "${PupCore.memberNameOf(state, r.pup)} pts"
    } else {
        "Points"
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PupAvatar(look = look, size = 44.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.profile.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = p.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$roleLabel · ${DateRecurrence.fmtDateLong(System.currentTimeMillis())}",
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted
                    )
                }
                OutlinedButton(
                    onClick = onTogglePause,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.defaultMinSize(minHeight = 40.dp).testTag("toggle_pause_button")
                ) {
                    Icon(
                        imageVector = if (state.settings.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = if (state.settings.paused) "Resume reminders" else "Pause reminders",
                        tint = if (state.settings.paused) p.accent else p.muted,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (state.settings.paused) "Resume" else "Pause", style = MaterialTheme.typography.labelMedium)
                }
            }

            val progress = if (summary.today.due > 0) summary.today.done.toFloat() / summary.today.due else 1f
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = p.accent,
                trackColor = p.line
            )

            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LedgerCell(
                    label = pointsOwnerText,
                    value = "${summary.balance}",
                    accent = p.gold,
                    modifier = Modifier.weight(1f)
                )
                VerticalDivider(color = p.line)
                LedgerCell(
                    label = "Done today",
                    value = "${summary.today.done}/${summary.today.due}",
                    accent = p.mint,
                    modifier = Modifier.weight(1f)
                )
                VerticalDivider(color = p.line)
                LedgerCell(
                    label = "Streak",
                    value = "${summary.streak.current}d",
                    accent = p.ink,
                    modifier = Modifier.weight(1f)
                )
            }

            if (pendingProofsCount > 0 || pendingRequestsCount > 0) {
                HorizontalDivider(color = p.line)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (pendingProofsCount > 0) {
                        TextButton(
                            onClick = onJumpProofs,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                        ) {
                            Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = p.accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("$pendingProofsCount proof to review", color = p.accent)
                        }
                    }
                    if (pendingRequestsCount > 0) {
                        TextButton(
                            onClick = onJumpRewards,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = p.gold, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("$pendingRequestsCount pending request", color = p.gold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerCell(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    val p = LocalPupPalette.current
    Column(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = PupType.monoLarge, color = accent)
    }
}

@Composable
fun QuickCheckinRow(
    latestColor: String?,
    onSelectColor: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val items = listOf(
        Triple("green", "Green", "All good"),
        Triple("yellow", "Yellow", "Go easy"),
        Triple("red", "Red", "Pause")
    )
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { idx, (key, title, sub) ->
                if (idx > 0) VerticalDivider(color = p.line)
                val c = checkinColor(key, p)
                val active = latestColor == key
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 52.dp)
                        .background(if (active) c.copy(alpha = 0.16f) else Color.Transparent)
                        .clickable { onSelectColor(key) }
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                        .testTag("quick_checkin_$key"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(c)
                    )
                    Column {
                        Text(title, style = MaterialTheme.typography.labelLarge, color = if (active) p.ink else p.muted)
                        Text(sub, style = MaterialTheme.typography.labelSmall, color = p.muted)
                    }
                }
            }
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    actionText: String? = null,
    onAction: (() -> Unit)? = null
) {
    val p = LocalPupPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = p.ink)
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        }
        if (actionText != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) {
                Text(actionText, color = p.accent, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
fun EmptyCard(icon: ImageVector, title: String, subtitle: String) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = p.muted,
                modifier = Modifier.size(20.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        }
    }
}
