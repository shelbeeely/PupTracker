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
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puptracker.app.R
import com.puptracker.app.core.*
import com.puptracker.app.ui.SyncUiStatus
import com.puptracker.app.ui.roleTitle
import com.puptracker.app.ui.theme.LocalPupPalette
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
    val borderWidth = when (look.frame) {
        "plain" -> 1.dp
        "ring" -> 3.dp
        else -> 3.dp
    }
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
                Text(look.emoji, fontSize = (size.value * 0.46f).sp)
            }
            if (look.frame == "collar") {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(size * 0.16f)
                        .background(tint.copy(alpha = 0.85f))
                )
            }
        }
        if (look.badge.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.36f)
                    .clip(CircleShape)
                    .background(p.panel)
                    .border(1.dp, p.line, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(look.badge, fontSize = (size.value * 0.2f).sp)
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
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        states.forEach { st ->
            val pid = SyncMerge.relKey(st)
            val selected = pid == activeRelId
            val name = st.partner?.let { PupCore.memberNameOf(st, it.deviceId) } ?: "Solo"
            val look = st.partner?.let { PupCore.avatarLookFromMember(st.members[it.deviceId], it.role) }
                ?: PupCore.avatarLook(st.profile)
            FilterChip(
                selected = selected,
                onClick = { onSelect(pid) },
                label = { Text("${look.emoji} $name") },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("rel_chip_$pid"),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = p.accent.copy(alpha = 0.22f),
                    selectedLabelColor = p.ink
                )
            )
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
        !isPaired -> "On this device"
        isLiveListening -> "Live • $activePartnerName"
        sync.peers.any { it.line == "online" } -> "Connected • $activePartnerName"
        else -> "Paired • $activePartnerName"
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = p.panelElevated,
        border = BorderStroke(1.dp, if (isPaired) p.mint.copy(alpha = 0.45f) else p.line),
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clickable { if (isPaired) onSyncNow() else onOpenSettings() }
            .testTag("sync_status_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (isPaired) p.mint else p.muted)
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
                    tint = p.accent,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun PauseBanner(onResume: () -> Unit) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panelElevated,
        border = BorderStroke(1.dp, p.accent.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("🌙", fontSize = 22.sp)
            Text(
                "Taking a break. Reminders are paused gently and nothing is lost.",
                style = MaterialTheme.typography.bodyMedium,
                color = p.ink,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = onResume,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("resume_pause_button")
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Resume")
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
        shape = MaterialTheme.shapes.medium,
        color = tone.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, tone.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(modifier = Modifier.size(14.dp).clip(CircleShape).background(tone))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isRed) "$partnerName called red" else "$partnerName checked in yellow",
                    style = MaterialTheme.typography.titleSmall,
                    color = p.ink
                )
                val desc = buildString {
                    append(if (isRed) "Please pause pressure and check in gently." else "Going gently right now.")
                    if (alert.note.isNotEmpty() && !alert.`private`) append(" “${alert.note}”")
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
        "${PupCore.memberNameOf(state, r.pup)}'s points"
    } else {
        "Your points"
    }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = p.panel),
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box {
            Image(
                painter = painterResource(id = R.drawable.img_cozy_banner),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .alpha(0.22f)
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(p.panel.copy(alpha = 0.45f), p.panel.copy(alpha = 0.96f))
                        )
                    )
            )
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PupAvatar(look = look, size = 60.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "TODAY'S CHECK-IN",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.accent
                        )
                        Text(
                            "Hello, ${state.profile.name}!",
                            style = MaterialTheme.typography.headlineMedium,
                            color = p.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "$roleLabel • ${DateRecurrence.fmtDateLong(System.currentTimeMillis())}",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.muted
                        )
                    }
                    IconButton(
                        onClick = onTogglePause,
                        modifier = Modifier.size(48.dp).testTag("toggle_pause_button")
                    ) {
                        Icon(
                            imageVector = if (state.settings.paused) Icons.Rounded.PlayArrow else Icons.Rounded.PauseCircle,
                            contentDescription = if (state.settings.paused) "Resume reminders" else "Pause reminders",
                            tint = if (state.settings.paused) p.accent else p.muted
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    StatBadge(
                        label = pointsOwnerText,
                        value = "${summary.balance} pts",
                        accent = p.gold,
                        modifier = Modifier.weight(1f)
                    )
                    StatBadge(
                        label = "Today",
                        value = "${summary.today.done}/${summary.today.due}",
                        accent = p.mint,
                        modifier = Modifier.weight(1f)
                    )
                    StatBadge(
                        label = "Streak",
                        value = "${summary.streak.current}d",
                        accent = p.accent,
                        modifier = Modifier.weight(1f)
                    )
                }

                val progress = if (summary.today.due > 0) summary.today.done.toFloat() / summary.today.due else 1f
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(999.dp)),
                    color = p.accent,
                    trackColor = p.line
                )

                if (pendingProofsCount > 0 || pendingRequestsCount > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (pendingProofsCount > 0) {
                            AssistChip(
                                onClick = onJumpProofs,
                                label = { Text("📸 $pendingProofsCount proof to review") },
                                leadingIcon = { Icon(Icons.Rounded.Verified, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                        if (pendingRequestsCount > 0) {
                            AssistChip(
                                onClick = onJumpRewards,
                                label = { Text("🙋 $pendingRequestsCount request") },
                                leadingIcon = { Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatBadge(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.small,
        color = p.bgBottom.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, p.line),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, color = accent, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun QuickCheckinRow(
    latestColor: String?,
    onSelectColor: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Quick check-in", style = MaterialTheme.typography.titleSmall, color = p.ink)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                val items = listOf(
                    Triple("green", "🟢 Green", "All good"),
                    Triple("yellow", "🟡 Yellow", "Go easy"),
                    Triple("red", "🔴 Red", "Pause all")
                )
                items.forEach { (key, title, sub) ->
                    val c = checkinColor(key, p)
                    val active = latestColor == key
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (active) c.copy(alpha = 0.24f) else p.panelElevated,
                        border = BorderStroke(1.dp, if (active) c else p.line),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 52.dp)
                            .clickable { onSelectColor(key) }
                            .testTag("quick_checkin_$key")
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(title, style = MaterialTheme.typography.labelLarge, color = p.ink)
                            Text(sub, style = MaterialTheme.typography.labelSmall, color = p.muted)
                        }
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
            Text(title, style = MaterialTheme.typography.titleLarge, color = p.ink)
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
        }
        if (actionText != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                Text(actionText, color = p.accent)
            }
        }
    }
}

@Composable
fun EmptyCard(emoji: String, title: String, subtitle: String) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(emoji, fontSize = 30.sp)
            Text(title, style = MaterialTheme.typography.titleMedium, color = p.ink)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.muted)
        }
    }
}
