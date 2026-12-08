package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(key = "identity") {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        PupAvatar(look = PupCore.avatarLook(profile), size = 72.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Your Look", style = MaterialTheme.typography.titleMedium, color = p.ink)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onLaunchAvatarPicker,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("pick_avatar_photo")
                                ) {
                                    Text("Choose photo")
                                }
                                if (profile.photo.isNotEmpty()) {
                                    TextButton(onClick = { vm.updateProfile(photo = "") }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                                        Text("Remove", color = p.danger)
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it.take(PupLimits.NAME) },
                        label = { Text("Display name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("profile_name_input")
                    )
                    Button(
                        onClick = { vm.updateProfile(name = nameDraft) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("save_profile_name")
                    ) {
                        Text("Save name")
                    }

                    Text("Role", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PupConstants.ROLES.forEach { role ->
                            FilterChip(
                                selected = profile.role == role,
                                onClick = { vm.updateProfile(role = role) },
                                enabled = roleBlocked.isEmpty() || profile.role == role,
                                label = { Text(roleTitle(role, st.settings.roleNames)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("role_chip_$role")
                            )
                        }
                    }
                    if (roleBlocked.isNotEmpty()) {
                        Text(roleBlocked, style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                }
            }
        }

        item(key = "avatar_picker") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Avatar emoji", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PupConstants.ALL_AVATARS.forEach { emoji ->
                            val sel = profile.avatar == emoji
                            Surface(
                                shape = CircleShape,
                                color = if (sel) p.accent.copy(alpha = 0.25f) else p.panelElevated,
                                border = BorderStroke(1.dp, if (sel) p.accent else p.line),
                                modifier = Modifier.size(48.dp).clickable { vm.updateProfile(avatar = emoji) }
                            ) {
                                Box(contentAlignment = Alignment.Center) { Text(emoji, fontSize = 22.sp) }
                            }
                        }
                    }

                    Text("Collar / accent color", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PupConstants.COLLARS.forEach { col ->
                            val c = collarColor(col)
                            val sel = profile.collar == col
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(c)
                                    .border(if (sel) 3.dp else 1.dp, if (sel) p.ink else p.line, CircleShape)
                                    .clickable { vm.updateProfile(collar = col) }
                            )
                        }
                    }

                    Text("Frame style", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PupConstants.AVATAR_FRAMES.forEach { fr ->
                            FilterChip(
                                selected = profile.frame == fr,
                                onClick = { vm.updateProfile(frame = fr) },
                                label = { Text(fr.replaceFirstChar { it.uppercase() }) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    Text("Corner badge", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PupConstants.AVATAR_BADGES.forEach { badge ->
                            val sel = profile.badge == badge
                            Surface(
                                shape = CircleShape,
                                color = if (sel) p.accent.copy(alpha = 0.25f) else p.panelElevated,
                                border = BorderStroke(1.dp, if (sel) p.accent else p.line),
                                modifier = Modifier.size(48.dp).clickable { vm.updateProfile(badge = badge) }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(if (badge.isEmpty()) "None" else badge, fontSize = if (badge.isEmpty()) 11.sp else 20.sp, color = p.muted)
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "themes_card") {
            SectionHeader("Theme & role names")
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Color theme", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PupConstants.THEMES.forEach { tKey ->
                            val tp = paletteFor(tKey)
                            val sel = profile.theme == tKey
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = tp.panelElevated,
                                border = BorderStroke(2.dp, if (sel) tp.accent else p.line),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 52.dp)
                                    .clickable { vm.updateProfile(theme = tKey) }
                                    .testTag("theme_pick_$tKey")
                            ) {
                                Column(modifier = Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(modifier = Modifier.size(16.dp).clip(CircleShape).background(tp.accent))
                                    Spacer(Modifier.height(4.dp))
                                    Text(tKey.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelSmall, color = tp.ink)
                                }
                            }
                        }
                    }

                    Text("Role labels", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PupConstants.ROLE_NAMES.forEach { (key, pair) ->
                            FilterChip(
                                selected = st.settings.roleNames == key,
                                onClick = { vm.updateSettings { it.roleNames = key } },
                                label = { Text("${pair.first} / ${pair.second}") },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
