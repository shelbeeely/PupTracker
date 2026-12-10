package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puptracker.app.core.PupConstants
import com.puptracker.app.core.PupCore
import com.puptracker.app.core.PupLimits
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.components.PupAvatar
import com.puptracker.app.ui.components.SectionHeader
import com.puptracker.app.ui.roleTitle
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.collarColor
import com.puptracker.app.ui.theme.paletteFor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    ui: PupUiState,
    vm: PupViewModel,
    onLaunchAvatarPicker: () -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val st = ui.state
    val profile = st.profile
    val roleBlocked = remember(st) { PupCore.roleChangeBlocked(st) }
    var nameDraft by remember(profile.name) { mutableStateOf(profile.name) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(key = "identity") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        PupAvatar(look = PupCore.avatarLook(profile), size = 64.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium, color = p.ink)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onLaunchAvatarPicker,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("pick_avatar_photo")
                                ) {
                                    Text("Choose photo")
                                }
                                if (profile.photo.isNotEmpty()) {
                                    TextButton(onClick = { vm.updateProfile(photo = "") }, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) {
                                        Text("Remove", color = p.danger)
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = p.line)

                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = nameDraft,
                                onValueChange = { nameDraft = it.take(PupLimits.NAME) },
                                label = { Text("Display name") },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("profile_name_input")
                            )
                            Button(
                                onClick = { vm.updateProfile(name = nameDraft) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.defaultMinSize(minHeight = 52.dp).testTag("save_profile_name")
                            ) {
                                Text("Save")
                            }
                        }

                        Text("Role", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = p.bgBottom,
                            border = BorderStroke(1.dp, p.line),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                PupConstants.ROLES.forEachIndexed { idx, role ->
                                    if (idx > 0) VerticalDivider(color = p.line)
                                    val selected = profile.role == role
                                    val enabled = roleBlocked.isEmpty() || selected
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 44.dp)
                                            .background(if (selected) p.accent.copy(alpha = 0.18f) else Color.Transparent)
                                            .clickable(enabled = enabled) { vm.updateProfile(role = role) }
                                            .testTag("role_chip_$role"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = roleTitle(role, st.settings.roleNames),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (!enabled) p.muted.copy(alpha = 0.45f) else if (selected) p.ink else p.muted
                                        )
                                    }
                                }
                            }
                        }
                        if (roleBlocked.isNotEmpty()) {
                            Text(roleBlocked, style = MaterialTheme.typography.bodySmall, color = p.muted)
                        }
                    }
                }
            }
        }

        item(key = "avatar_h") { SectionHeader("Avatar & collar") }
        item(key = "avatar_picker") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Avatar icon", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PupConstants.ALL_AVATARS.forEach { emoji ->
                                val sel = profile.avatar == emoji
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = if (sel) p.accent.copy(alpha = 0.22f) else p.panelElevated,
                                    border = BorderStroke(1.dp, if (sel) p.accent else p.line),
                                    modifier = Modifier.size(48.dp).clickable { vm.updateProfile(avatar = emoji) }
                                ) {
                                    Box(contentAlignment = Alignment.Center) { Text(emoji, fontSize = 20.sp) }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = p.line)

                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Collar color", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PupConstants.COLLARS.forEach { col ->
                                val c = collarColor(col)
                                val sel = profile.collar == col
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(c)
                                        .border(if (sel) 2.dp else 1.dp, if (sel) p.ink else p.line, RoundedCornerShape(8.dp))
                                        .clickable { vm.updateProfile(collar = col) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (sel) {
                                        Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Color(0xFF121212), modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = p.line)

                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Frame style", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PupConstants.AVATAR_FRAMES.forEach { fr ->
                                FilterChip(
                                    selected = profile.frame == fr,
                                    onClick = { vm.updateProfile(frame = fr) },
                                    label = { Text(fr.replaceFirstChar { it.uppercase() }) },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = p.line)

                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Corner badge", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PupConstants.AVATAR_BADGES.forEach { badge ->
                                val sel = profile.badge == badge
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = if (sel) p.accent.copy(alpha = 0.22f) else p.panelElevated,
                                    border = BorderStroke(1.dp, if (sel) p.accent else p.line),
                                    modifier = Modifier.size(48.dp).clickable { vm.updateProfile(badge = badge) }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(if (badge.isEmpty()) "None" else badge, fontSize = if (badge.isEmpty()) 11.sp else 18.sp, color = p.muted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "themes_h") { SectionHeader("Theme & role labels") }
        item(key = "themes_card") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Color theme", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            PupConstants.THEMES.forEach { tKey ->
                                val tp = paletteFor(tKey)
                                val sel = profile.theme == tKey
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = tp.bgBottom,
                                    border = BorderStroke(if (sel) 2.dp else 1.dp, if (sel) tp.accent else p.line),
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 56.dp)
                                        .clickable { vm.updateProfile(theme = tKey) }
                                        .testTag("theme_pick_$tKey")
                                ) {
                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(6.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(tp.accent)
                                        )
                                        Text(tKey.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelSmall, color = tp.ink)
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = p.line)

                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Role labels", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            PupConstants.ROLE_NAMES.forEach { (key, pair) ->
                                FilterChip(
                                    selected = st.settings.roleNames == key,
                                    onClick = { vm.updateSettings { it.roleNames = key } },
                                    label = { Text("${pair.first} / ${pair.second}") },
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
