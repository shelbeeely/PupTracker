package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puptracker.app.core.*
import com.puptracker.app.ui.PupDialog
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.components.EmptyCard
import com.puptracker.app.ui.components.SectionHeader
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.checkinColor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckinScreen(
    ui: PupUiState,
    vm: PupViewModel,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val st = ui.state
    val now = System.currentTimeMillis()
    val dots = remember(st) { PupCoreFeatures.checkinHistory(st, st.deviceId, now, 14) }
    val notes = remember(st) { PupCoreFeatures.visibleNotes(st, now) }
    val letters = remember(st) { st.letters.filter { !it.deleted }.sortedByDescending { it.at } }
    val partnerCheckins = remember(st) {
        val pid = st.partner?.deviceId
        if (pid == null) emptyList()
        else st.checkins.filter { !it.deleted && !it.`private` && it.by == pid }.sortedByDescending { it.at }.take(6)
    }
    val myCheckins = remember(st) {
        st.checkins.filter { !it.deleted && it.by == st.deviceId }.sortedByDescending { it.at }.take(6)
    }

    var color by remember { mutableStateOf("green") }
    var mood by remember { mutableIntStateOf(4) }
    var selectedNeeds by remember { mutableStateOf(setOf<String>()) }
    var note by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(key = "dot_history") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Last 14 days", style = MaterialTheme.typography.titleSmall, color = p.ink)
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        dots.forEach { d ->
                            val dotC = d.color?.let { checkinColor(it, p) } ?: p.line
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(if (d.color != null) dotC else p.panelElevated)
                                    .border(1.dp, dotC, CircleShape)
                            )
                        }
                    }
                }
            }
        }

        item(key = "composer") {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("How are you right now?", style = MaterialTheme.typography.titleMedium, color = p.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf("green" to "🟢 Green", "yellow" to "🟡 Yellow", "red" to "🔴 Red").forEach { (key, label) ->
                            val c = checkinColor(key, p)
                            FilterChip(
                                selected = color == key,
                                onClick = { color = key },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("checkin_choice_$key"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = c.copy(alpha = 0.25f)
                                )
                            )
                        }
                    }
                    Text("Mood", style = MaterialTheme.typography.labelMedium, color = p.muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1 to "😞", 2 to "😕", 3 to "😐", 4 to "🙂", 5 to "🥰").forEach { (valMood, emoji) ->
                            Surface(
                                shape = CircleShape,
                                color = if (mood == valMood) p.accent.copy(alpha = 0.28f) else p.panelElevated,
                                border = BorderStroke(1.dp, if (mood == valMood) p.accent else p.line),
                                modifier = Modifier
                                    .size(48.dp)
                                    .clickable { mood = if (mood == valMood) 0 else valMood }
                            ) {
                                Box(contentAlignment = Alignment.Center) { Text(emoji, fontSize = 20.sp) }
                            }
                        }
                    }
                    Text("Needs right now", style = MaterialTheme.typography.labelMedium, color = p.muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        PupConstants.NEEDS.forEach { need ->
                            val sel = need in selectedNeeds
                            FilterChip(
                                selected = sel,
                                onClick = { selectedNeeds = if (sel) selectedNeeds - need else selectedNeeds + need },
                                label = { Text(need.replaceFirstChar { it.uppercase() }) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it.take(PupLimits.CHECKIN_NOTE) },
                        label = { Text("Note (optional)") },
                        modifier = Modifier.fillMaxWidth().testTag("checkin_note_input")
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = isPrivate, onCheckedChange = { isPrivate = it })
                            Text("Keep private on this phone", style = MaterialTheme.typography.bodySmall, color = p.muted)
                        }
                        Button(
                            onClick = {
                                vm.quickCheckin(color, mood, selectedNeeds.toList(), note, isPrivate)
                                note = ""
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentInk),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("save_checkin_button")
                        ) {
                            Text("Save check-in")
                        }
                    }
                }
            }
        }

        if (partnerCheckins.isNotEmpty()) {
            item(key = "partner_checkins_h") {
                SectionHeader("From ${PupCore.memberNameOf(st, st.partner!!.deviceId)}")
            }
            items(partnerCheckins, key = { "pc-${it.id}" }) { c ->
                CheckinEntryCard(c, mine = false, onDelete = {})
            }
        }

        if (myCheckins.isNotEmpty()) {
            item(key = "my_checkins_h") {
                SectionHeader("Your recent check-ins")
            }
            items(myCheckins, key = { "mc-${it.id}" }) { c ->
                CheckinEntryCard(c, mine = true, onDelete = { vm.deleteCheckin(c.id) })
            }
        }

        item(key = "letters_h") {
            SectionHeader(
                title = "Sealed letters (${letters.size})",
                subtitle = "Time-locked or goal-locked kind words",
                actionText = "+ Seal letter",
                onAction = { vm.openDialog(PupDialog.LetterEditor(null)) }
            )
        }
        if (letters.isEmpty()) {
            item(key = "letters_empty") {
                EmptyCard("💌", "No sealed letters", "Write a letter that opens on a date or when a training goal finishes.")
            }
        } else {
            items(letters, key = { "lt-${it.id}" }) { letter ->
                val ready = PupCoreFeatures.letterReady(st, letter, now)
                val toMe = letter.to == st.deviceId
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, if (toMe && ready && letter.openedAt == 0L) p.accent else p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (letter.openedAt > 0L || (toMe && ready)) Icons.Rounded.MailOutline else Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = if (toMe && ready) p.accent else p.muted
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(letter.title.ifEmpty { "Sealed letter" }, style = MaterialTheme.typography.titleSmall, color = p.ink)
                            val meta = when {
                                letter.openedAt > 0L -> "Opened ${DateRecurrence.fmtWhen(letter.openedAt, now)}"
                                letter.opensAt.isNotEmpty() -> "Opens ${DateRecurrence.fmtDue(letter.opensAt, now)}"
                                else -> "Unlocks when goal finishes"
                            }
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = p.muted)
                        }
                        if (toMe && letter.openedAt > 0L) {
                            TextButton(onClick = { vm.openDialog(PupDialog.LetterReader(letter)) }) { Text("Read") }
                        } else if (toMe && ready) {
                            Button(onClick = { vm.openLetter(letter) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Open") }
                        } else if (letter.by == st.deviceId && letter.openedAt == 0L) {
                            IconButton(onClick = { vm.openDialog(PupDialog.LetterEditor(letter)) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit letter", tint = p.muted)
                            }
                        }
                        if (letter.by == st.deviceId || (toMe && letter.openedAt > 0L)) {
                            IconButton(onClick = { vm.deleteLetter(letter.id) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete letter", tint = p.danger)
                            }
                        }
                    }
                }
            }
        }

        item(key = "notes_h") {
            SectionHeader(
                title = "Kind notes & clicks (${notes.size})",
                actionText = "+ Write note",
                onAction = { vm.openDialog(PupDialog.PraiseComposer(click = false)) }
            )
        }
        if (notes.isEmpty()) {
            item(key = "notes_empty") {
                EmptyCard("💖", "No notes yet", "Send encouraging words, praise, or clicks.")
            }
        } else {
            items(notes.take(30), key = { "nt-${it.id}" }) { n ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(n.emoji, fontSize = 24.sp)
                        Column(modifier = Modifier.weight(1f)) {
                            val header = buildString {
                                append(if (n.by == st.deviceId) "You" else PupCore.memberNameOf(st, n.by))
                                if (n.clicks > 0) append(" • 🔔 ×${n.clicks}")
                                if (n.points > 0) append(" • +${n.points} pts")
                                append(" • ${DateRecurrence.fmtWhen(n.at, now)}")
                            }
                            Text(header, style = MaterialTheme.typography.labelSmall, color = p.accent)
                            if (n.text.isNotEmpty()) {
                                Text(n.text, style = MaterialTheme.typography.bodyMedium, color = p.ink)
                            }
                        }
                        IconButton(onClick = { vm.hideNote(n.id) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.VisibilityOff, contentDescription = "Hide note", tint = p.muted)
                        }
                        if (n.by == st.deviceId) {
                            IconButton(onClick = { vm.deleteNote(n.id) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete note", tint = p.danger)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckinEntryCard(c: Checkin, mine: Boolean, onDelete: () -> Unit) {
    val p = LocalPupPalette.current
    val tone = checkinColor(c.color, p)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = p.panel,
        border = BorderStroke(1.dp, tone.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(tone))
            Column(modifier = Modifier.weight(1f)) {
                val head = buildString {
                    append(c.color.replaceFirstChar { it.uppercase() })
                    if (c.mood in 1..5) append(" • Mood ${c.mood}/5")
                    if (c.`private`) append(" • 🔒 Private")
                    append(" • ${DateRecurrence.fmtWhen(c.at)}")
                }
                Text(head, style = MaterialTheme.typography.labelMedium, color = p.ink)
                if (c.needs.isNotEmpty()) {
                    Text("Needs: ${c.needs.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = p.accent)
                }
                if (c.note.isNotEmpty()) {
                    Text(c.note, style = MaterialTheme.typography.bodySmall, color = p.muted)
                }
            }
            if (mine) {
                IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete check-in", tint = p.danger)
                }
            }
        }
    }
}
