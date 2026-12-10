package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.puptracker.app.core.*
import com.puptracker.app.ui.PupDialog
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.components.EmptyCard
import com.puptracker.app.ui.components.SectionHeader
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.PupType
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
        contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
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
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Last 14 days", style = MaterialTheme.typography.titleSmall, color = p.ink)
                        Text("${dots.count { it.color != null }}/14 logged", style = PupType.monoSmall, color = p.muted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                        dots.forEach { d ->
                            val dotC = d.color?.let { checkinColor(it, p) } ?: p.line
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(if (d.color != null) dotC else p.panelElevated)
                                    .border(1.dp, dotC, RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
            }
        }

        item(key = "composer") {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panel,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Log check-in", style = MaterialTheme.typography.titleMedium, color = p.ink)

                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = p.bgBottom,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            listOf("green" to "Green", "yellow" to "Yellow", "red" to "Red").forEachIndexed { idx, (key, label) ->
                                if (idx > 0) VerticalDivider(color = p.line)
                                val c = checkinColor(key, p)
                                val active = color == key
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .background(if (active) c.copy(alpha = 0.18f) else Color.Transparent)
                                        .clickable { color = key }
                                        .testTag("checkin_choice_$key"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(c))
                                    Spacer(Modifier.width(7.dp))
                                    Text(label, style = MaterialTheme.typography.labelLarge, color = if (active) p.ink else p.muted)
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Mood scale", style = MaterialTheme.typography.labelMedium, color = p.muted)
                        Text(
                            when (mood) {
                                1 -> "1 · Very low"
                                2 -> "2 · Low"
                                3 -> "3 · Steady"
                                4 -> "4 · Good"
                                5 -> "5 · Great"
                                else -> "Unset"
                            },
                            style = PupType.monoSmall,
                            color = p.accent
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        (1..5).forEach { valMood ->
                            val selected = mood == valMood
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (selected) p.accent.copy(alpha = 0.22f) else p.panelElevated,
                                border = BorderStroke(1.dp, if (selected) p.accent else p.line),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { mood = if (selected) 0 else valMood }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("$valMood", style = PupType.monoMedium, color = if (selected) p.ink else p.muted)
                                }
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
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it.take(PupLimits.CHECKIN_NOTE) },
                        label = { Text("Note (optional)") },
                        modifier = Modifier.fillMaxWidth().testTag("checkin_note_input")
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { isPrivate = !isPrivate }
                        ) {
                            Checkbox(checked = isPrivate, onCheckedChange = { isPrivate = it })
                            Text("Keep private on this phone", style = MaterialTheme.typography.bodySmall, color = p.muted)
                        }
                        Button(
                            onClick = {
                                vm.quickCheckin(color, mood, selectedNeeds.toList(), note, isPrivate)
                                note = ""
                            },
                            shape = MaterialTheme.shapes.small,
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
            item(key = "partner_checkins_list") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        partnerCheckins.forEachIndexed { idx, c ->
                            if (idx > 0) HorizontalDivider(color = p.line)
                            CheckinTimelineRow(c, mine = false, onDelete = {})
                        }
                    }
                }
            }
        }

        if (myCheckins.isNotEmpty()) {
            item(key = "my_checkins_h") {
                SectionHeader("Your recent check-ins")
            }
            item(key = "my_checkins_list") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        myCheckins.forEachIndexed { idx, c ->
                            if (idx > 0) HorizontalDivider(color = p.line)
                            CheckinTimelineRow(c, mine = true, onDelete = { vm.deleteCheckin(c.id) })
                        }
                    }
                }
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
                EmptyCard(
                    icon = Icons.Rounded.MailOutline,
                    title = "No sealed letters",
                    subtitle = "Write a letter that opens on a date or when a training goal finishes."
                )
            }
        } else {
            item(key = "letters_list") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        letters.forEachIndexed { idx, letter ->
                            if (idx > 0) HorizontalDivider(color = p.line)
                            val ready = PupCoreFeatures.letterReady(st, letter, now)
                            val toMe = letter.to == st.deviceId
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                            ) {
                                if (toMe && ready && letter.openedAt == 0L) {
                                    Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(p.accent))
                                }
                                Row(
                                    modifier = Modifier.weight(1f).padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = if (letter.openedAt > 0L || (toMe && ready)) Icons.Rounded.MailOutline else Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = if (toMe && ready) p.accent else p.muted,
                                        modifier = Modifier.size(18.dp)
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
                                        Button(
                                            onClick = { vm.openLetter(letter) },
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                        ) { Text("Open") }
                                    } else if (letter.by == st.deviceId && letter.openedAt == 0L) {
                                        IconButton(onClick = { vm.openDialog(PupDialog.LetterEditor(letter)) }, modifier = Modifier.size(44.dp)) {
                                            Icon(Icons.Rounded.Edit, contentDescription = "Edit letter", tint = p.muted, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                    if (letter.by == st.deviceId || (toMe && letter.openedAt > 0L)) {
                                        IconButton(onClick = { vm.deleteLetter(letter.id) }, modifier = Modifier.size(44.dp)) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete letter", tint = p.danger, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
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
                EmptyCard(
                    icon = Icons.Rounded.EditNote,
                    title = "No notes yet",
                    subtitle = "Send encouraging words, praise, or clicks."
                )
            }
        } else {
            item(key = "notes_list") {
                val slice = notes.take(30)
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        slice.forEachIndexed { idx, n ->
                            if (idx > 0) HorizontalDivider(color = p.line)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .background(p.panelElevated, MaterialTheme.shapes.small),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(n.emoji)
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    val header = buildString {
                                        append(if (n.by == st.deviceId) "You" else PupCore.memberNameOf(st, n.by))
                                        if (n.clicks > 0) append(" · ${n.clicks} click${if (n.clicks == 1) "" else "s"}")
                                        if (n.points > 0) append(" · +${n.points} pts")
                                        append(" · ${DateRecurrence.fmtWhen(n.at, now)}")
                                    }
                                    Text(header, style = MaterialTheme.typography.labelSmall, color = p.accent)
                                    if (n.text.isNotEmpty()) {
                                        Text(n.text, style = MaterialTheme.typography.bodyMedium, color = p.ink)
                                    }
                                }
                                IconButton(onClick = { vm.hideNote(n.id) }, modifier = Modifier.size(40.dp)) {
                                    Icon(Icons.Rounded.VisibilityOff, contentDescription = "Hide note", tint = p.muted, modifier = Modifier.size(18.dp))
                                }
                                if (n.by == st.deviceId) {
                                    IconButton(onClick = { vm.deleteNote(n.id) }, modifier = Modifier.size(40.dp)) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete note", tint = p.danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckinTimelineRow(c: Checkin, mine: Boolean, onDelete: () -> Unit) {
    val p = LocalPupPalette.current
    val tone = checkinColor(c.color, p)
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(tone))
        Row(
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(c.color.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelLarge, color = p.ink)
                    if (c.mood in 1..5) {
                        Text("Mood ${c.mood}/5", style = PupType.monoSmall, color = p.muted)
                    }
                    if (c.`private`) {
                        Icon(Icons.Rounded.Lock, contentDescription = "Private", tint = p.muted, modifier = Modifier.size(13.dp))
                    }
                    Text(DateRecurrence.fmtWhen(c.at), style = MaterialTheme.typography.labelSmall, color = p.muted)
                }
                if (c.needs.isNotEmpty()) {
                    Text("Needs: ${c.needs.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = p.accent)
                }
                if (c.note.isNotEmpty()) {
                    Text(c.note, style = MaterialTheme.typography.bodySmall, color = p.muted)
                }
            }
            if (mine) {
                IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete check-in", tint = p.danger, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}
