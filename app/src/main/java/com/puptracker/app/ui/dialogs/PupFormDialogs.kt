package com.puptracker.app.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.puptracker.app.core.*
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.theme.LocalPupPalette
import java.util.Calendar

private val DAY_LABELS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

@Composable
internal fun FormDialogCard(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val p = LocalPupPalette.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = p.panel,
            border = BorderStroke(1.dp, p.line),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .widthIn(max = 560.dp)
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(title, style = MaterialTheme.typography.titleLarge, color = p.ink)
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close dialog", tint = p.muted)
                    }
                }
                HorizontalDivider(color = p.line)
                content()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditorDialog(
    editing: PupTask?,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val defaultDue = remember(editing) {
        editing?.due ?: DateRecurrence.formatLocal(System.currentTimeMillis() + PupConstants.HOUR_MS)
    }
    var title by remember(editing) { mutableStateOf(editing?.title ?: "") }
    var due by remember(editing) { mutableStateOf(defaultDue) }
    var pointsText by remember(editing) { mutableStateOf((editing?.points ?: 10).toString()) }
    var note by remember(editing) { mutableStateOf(editing?.note ?: "") }
    var repeatFreq by remember(editing) { mutableStateOf(editing?.repeat?.freq ?: "none") }
    var repeatIntervalText by remember(editing) { mutableStateOf((editing?.repeat?.interval ?: 1).toString()) }
    var repeatDays by remember(editing) { mutableStateOf(editing?.repeat?.days ?: emptyList()) }
    var repeatUntil by remember(editing) { mutableStateOf(editing?.repeat?.until ?: "") }
    var proofPhotos by remember(editing) { mutableIntStateOf(editing?.proof?.photos ?: 0) }
    var proofVoice by remember(editing) { mutableStateOf(editing?.proof?.voice ?: false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = if (editing == null) "Add task" else "Edit task",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= PupLimits.TITLE) title = it; errorMsg = null },
            label = { Text("Task title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("task_title_input")
        )

        OutlinedTextField(
            value = due,
            onValueChange = { due = it; errorMsg = null },
            label = { Text("Due (YYYY-MM-DDTHH:MM)") },
            supportingText = { Text(DateRecurrence.fmtDue(due)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("task_due_input")
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        ) {
            AssistChip(
                onClick = { due = DateRecurrence.formatLocal(System.currentTimeMillis() + PupConstants.HOUR_MS) },
                label = { Text("+1 hour") },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            AssistChip(
                onClick = {
                    val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 20); set(Calendar.MINUTE, 0) }
                    due = DateRecurrence.formatLocal(cal.timeInMillis)
                },
                label = { Text("Tonight 8pm") },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            AssistChip(
                onClick = {
                    val cal = Calendar.getInstance().apply {
                        add(Calendar.DAY_OF_MONTH, 1)
                        set(Calendar.HOUR_OF_DAY, 9)
                        set(Calendar.MINUTE, 0)
                    }
                    due = DateRecurrence.formatLocal(cal.timeInMillis)
                },
                label = { Text("Tomorrow 9am") },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        OutlinedTextField(
            value = pointsText,
            onValueChange = { pointsText = it.filter { ch -> ch.isDigit() }.take(3); errorMsg = null },
            label = { Text("Points (0–${PupLimits.POINTS_MAX})") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("task_points_input")
        )

        OutlinedTextField(
            value = note,
            onValueChange = { if (it.length <= PupLimits.NOTE) note = it },
            label = { Text("Note (optional)") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("task_note_input")
        )

        Text("Repeat", style = MaterialTheme.typography.titleSmall, color = p.ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PupConstants.REPEAT_FREQS.forEach { freq ->
                FilterChip(
                    selected = repeatFreq == freq,
                    onClick = { repeatFreq = freq },
                    label = { Text(freq.replaceFirstChar { it.uppercase() }) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        if (repeatFreq != "none") {
            if (repeatFreq != "weekdays") {
                OutlinedTextField(
                    value = repeatIntervalText,
                    onValueChange = { repeatIntervalText = it.filter { ch -> ch.isDigit() }.take(2) },
                    label = { Text("Every N ${repeatFreq}") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (repeatFreq == "weekly") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DAY_LABELS.forEachIndexed { idx, label ->
                        val active = idx in repeatDays
                        FilterChip(
                            selected = active,
                            onClick = {
                                repeatDays = if (active) repeatDays - idx else (repeatDays + idx).sorted()
                            },
                            label = { Text(label) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }
            }
            OutlinedTextField(
                value = repeatUntil,
                onValueChange = { repeatUntil = it },
                label = { Text("End date YYYY-MM-DD (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Text("Proof required", style = MaterialTheme.typography.titleSmall, color = p.ink)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Photos required ($proofPhotos)", style = MaterialTheme.typography.bodyMedium, color = p.ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { if (proofPhotos > 0) proofPhotos-- },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("−") }
                OutlinedButton(
                    onClick = { if (proofPhotos < PupLimits.PROOF_PHOTOS_MAX) proofPhotos++ },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("+") }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Voice note proof", style = MaterialTheme.typography.bodyMedium, color = p.ink)
            Switch(checked = proofVoice, onCheckedChange = { proofVoice = it })
        }

        if (errorMsg != null) {
            Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) { Text("Cancel") }
            Button(
                onClick = {
                    val pts = pointsText.toIntOrNull() ?: 0
                    val interval = (repeatIntervalText.toIntOrNull() ?: 1).coerceIn(1, PupLimits.INTERVAL)
                    val rule = RepeatRule(
                        freq = repeatFreq,
                        interval = if (repeatFreq == "weekdays") 1 else interval,
                        days = if (repeatFreq == "weekly") repeatDays else emptyList(),
                        until = repeatUntil.trim(),
                        start = editing?.repeat?.start ?: ""
                    )
                    val proof = if (proofPhotos > 0 || proofVoice) ProofSpec(proofPhotos, proofVoice) else null
                    errorMsg = vm.saveTask(editing?.id, title, due.trim(), pts, note, rule, proof)
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("save_task_button")
            ) { Text("Save") }
        }
    }
}

private data class MutableRoutineStep(
    val id: String?,
    val title: String,
    val points: String,
    val photos: Int,
    val voice: Boolean
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutineEditorDialog(
    editing: Routine?,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    var title by remember(editing) { mutableStateOf(editing?.title ?: "") }
    var emoji by remember(editing) { mutableStateOf(editing?.emoji ?: PupConstants.ROUTINE_EMOJI[0]) }
    var days by remember(editing) { mutableStateOf(editing?.days?.toList() ?: listOf(1, 2, 3, 4, 5)) }
    var by by remember(editing) { mutableStateOf(editing?.by ?: "09:00") }
    var bonusText by remember(editing) { mutableStateOf((editing?.bonus ?: 5).toString()) }
    var active by remember(editing) { mutableStateOf(editing?.active ?: true) }
    var steps by remember(editing) {
        mutableStateOf(
            editing?.steps?.map {
                MutableRoutineStep(it.id, it.title, it.points.toString(), it.proof?.photos ?: 0, it.proof?.voice ?: false)
            } ?: listOf(MutableRoutineStep(null, "", "5", 0, false))
        )
    }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = if (editing == null) "Add routine" else "Edit routine",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= PupLimits.ROUTINE_TITLE) title = it; errorMsg = null },
            label = { Text("Routine name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("routine_title_input")
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        ) {
            PupConstants.ROUTINE_EMOJI.forEach { e ->
                FilterChip(
                    selected = emoji == e,
                    onClick = { emoji = e },
                    label = { Text(e, fontSize = 18.sp) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        Text("Days", style = MaterialTheme.typography.titleSmall, color = p.ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DAY_LABELS.forEachIndexed { idx, label ->
                val picked = idx in days
                FilterChip(
                    selected = picked,
                    onClick = { days = if (picked) days - idx else (days + idx).sorted() },
                    label = { Text(label) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = by,
                onValueChange = { by = it; errorMsg = null },
                label = { Text("Due by (HH:MM)") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = bonusText,
                onValueChange = { bonusText = it.filter { ch -> ch.isDigit() }.take(2) },
                label = { Text("Streak bonus") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Routine active", style = MaterialTheme.typography.bodyMedium, color = p.ink)
            Switch(checked = active, onCheckedChange = { active = it })
        }

        Text("Steps (${steps.size}/${PupLimits.ROUTINE_STEPS})", style = MaterialTheme.typography.titleSmall, color = p.ink)
        steps.forEachIndexed { idx, st ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = p.panelElevated,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = st.title,
                            onValueChange = { v ->
                                if (v.length <= PupLimits.TITLE) {
                                    steps = steps.toMutableList().also { it[idx] = st.copy(title = v) }
                                }
                            },
                            label = { Text("Step ${idx + 1}") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = st.points,
                            onValueChange = { v ->
                                steps = steps.toMutableList().also { it[idx] = st.copy(points = v.filter { ch -> ch.isDigit() }.take(3)) }
                            },
                            label = { Text("Pts") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.width(76.dp)
                        )
                        if (steps.size > 1) {
                            IconButton(
                                onClick = { steps = steps.toMutableList().also { it.removeAt(idx) } },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Remove step", tint = p.danger)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = st.photos > 0,
                            onClick = {
                                steps = steps.toMutableList().also { it[idx] = st.copy(photos = if (st.photos > 0) 0 else 1) }
                            },
                            leadingIcon = { Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Photo proof") },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                        FilterChip(
                            selected = st.voice,
                            onClick = {
                                steps = steps.toMutableList().also { it[idx] = st.copy(voice = !st.voice) }
                            },
                            leadingIcon = { Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Voice") },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }
            }
        }

        if (steps.size < PupLimits.ROUTINE_STEPS) {
            OutlinedButton(
                onClick = { steps = steps + MutableRoutineStep(null, "", "5", 0, false) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Add step")
            }
        }

        if (errorMsg != null) {
            Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    val inputs = steps.map {
                        val proof = if (it.photos > 0 || it.voice) ProofSpec(it.photos, it.voice) else null
                        Validation.RoutineStepInput(it.id, it.title, it.points.toIntOrNull() ?: 0, proof)
                    }
                    errorMsg = vm.saveRoutine(
                        editing?.id,
                        title,
                        emoji,
                        days,
                        by.trim(),
                        bonusText.toIntOrNull() ?: 0,
                        inputs,
                        active
                    )
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("save_routine_button")
            ) {
                Text("Save")
            }
        }
    }
}

@Composable
fun RewardEditorDialog(
    editing: PupReward?,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    var title by remember(editing) { mutableStateOf(editing?.title ?: "") }
    var emoji by remember(editing) { mutableStateOf(editing?.emoji ?: PupConstants.REWARD_EMOJI[0]) }
    var costText by remember(editing) { mutableStateOf((editing?.cost ?: 20).toString()) }
    var desc by remember(editing) { mutableStateOf(editing?.description ?: "") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = if (editing == null) "Add reward" else "Edit reward",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= PupLimits.REWARD_TITLE) title = it; errorMsg = null },
            label = { Text("Reward name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("reward_title_input")
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        ) {
            PupConstants.REWARD_EMOJI.forEach { e ->
                FilterChip(
                    selected = emoji == e,
                    onClick = { emoji = e },
                    label = { Text(e, fontSize = 18.sp) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        OutlinedTextField(
            value = costText,
            onValueChange = { costText = it.filter { ch -> ch.isDigit() }.take(4); errorMsg = null },
            label = { Text("Cost (1–${PupLimits.REWARD_COST_MAX} points)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("reward_cost_input")
        )

        OutlinedTextField(
            value = desc,
            onValueChange = { if (it.length <= PupLimits.REWARD_DESCRIPTION) desc = it },
            label = { Text("Description (optional)") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth()
        )

        if (errorMsg != null) {
            Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    errorMsg = vm.saveReward(editing?.id, title, costText.toIntOrNull() ?: 10, emoji, desc)
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("save_reward_button")
            ) {
                Text("Save")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgreementEditorDialog(
    editing: Agreement?,
    initialKind: String,
    deviceId: String,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    var kind by remember(editing, initialKind) { mutableStateOf(editing?.kind ?: initialKind) }
    var title by remember(editing) { mutableStateOf(editing?.title ?: "") }
    var details by remember(editing) { mutableStateOf(editing?.details ?: "") }
    var reviewOn by remember(editing) { mutableStateOf(editing?.reviewOn ?: "") }
    var pointsText by remember(editing) { mutableStateOf((editing?.points ?: 5).toString()) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val canChangeKind = editing == null || editing.createdBy == deviceId
    val needsPoints = kind in listOf("consequence", "deduction", "selfclick", "missed")

    FormDialogCard(
        title = if (editing == null) "Add agreement" else "Edit agreement",
        onDismiss = onDismiss
    ) {
        Text("Kind", style = MaterialTheme.typography.titleSmall, color = p.ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PupConstants.AGREEMENT_KINDS.forEach { k ->
                FilterChip(
                    selected = kind == k,
                    onClick = { if (canChangeKind) kind = k },
                    enabled = canChangeKind,
                    label = { Text(k) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= PupLimits.AGREEMENT_TITLE) title = it; errorMsg = null },
            label = { Text("Title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("agreement_title_input")
        )

        OutlinedTextField(
            value = details,
            onValueChange = { if (it.length <= PupLimits.AGREEMENT_DETAILS) details = it },
            label = { Text("Details (optional)") },
            maxLines = 4,
            modifier = Modifier.fillMaxWidth()
        )

        if (needsPoints) {
            val ptsLabel = when (kind) {
                "deduction" -> "Max deduction (1–${PupLimits.PENALTY_MAX} pts)"
                "selfclick" -> "Self-click cost (0–${PupLimits.PENALTY_MAX} pts)"
                "missed" -> "Missed task penalty (0–${PupLimits.PENALTY_MAX} pts)"
                else -> "Points stake (0–${PupLimits.PENALTY_MAX})"
            }
            OutlinedTextField(
                value = pointsText,
                onValueChange = { pointsText = it.filter { ch -> ch.isDigit() }.take(2); errorMsg = null },
                label = { Text(ptsLabel) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        OutlinedTextField(
            value = reviewOn,
            onValueChange = { reviewOn = it; errorMsg = null },
            label = { Text("Review on date YYYY-MM-DD (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (errorMsg != null) {
            Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    val pts = if (needsPoints) (pointsText.toIntOrNull() ?: 0) else 0
                    errorMsg = vm.saveAgreement(editing?.id, kind, title, details, reviewOn.trim(), pts)
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("save_agreement_button")
            ) {
                Text("Save")
            }
        }
    }
}

private data class MutableGoalStage(
    val id: String?,
    val title: String,
    val points: String,
    val done: Boolean
)

@Composable
fun GoalEditorDialog(
    editing: TrainingGoal?,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    var title by remember(editing) { mutableStateOf(editing?.title ?: "") }
    var emoji by remember(editing) { mutableStateOf(editing?.emoji ?: PupConstants.GOAL_EMOJI[0]) }
    var details by remember(editing) { mutableStateOf(editing?.details ?: "") }
    var stages by remember(editing) {
        mutableStateOf(
            editing?.stages?.map {
                MutableGoalStage(it.id, it.title, it.points.toString(), it.doneAt > 0L)
            } ?: listOf(MutableGoalStage(null, "", "10", false))
        )
    }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = if (editing == null) "Add training goal" else "Edit training goal",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= PupLimits.GOAL_TITLE) title = it; errorMsg = null },
            label = { Text("Goal title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("goal_title_input")
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
        ) {
            PupConstants.GOAL_EMOJI.forEach { e ->
                FilterChip(
                    selected = emoji == e,
                    onClick = { emoji = e },
                    label = { Text(e, fontSize = 18.sp) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        OutlinedTextField(
            value = details,
            onValueChange = { if (it.length <= PupLimits.GOAL_DETAILS) details = it },
            label = { Text("Details (optional)") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth()
        )

        Text("Stages (${stages.size}/${PupLimits.GOAL_STAGES})", style = MaterialTheme.typography.titleSmall, color = p.ink)
        stages.forEachIndexed { idx, st ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = st.title,
                    onValueChange = { v ->
                        if (!st.done && v.length <= PupLimits.TITLE) {
                            stages = stages.toMutableList().also { it[idx] = st.copy(title = v) }
                        }
                    },
                    enabled = !st.done,
                    label = { Text(if (st.done) "Done stage ${idx + 1}" else "Stage ${idx + 1}") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = st.points,
                    onValueChange = { v ->
                        if (!st.done) {
                            stages = stages.toMutableList().also { it[idx] = st.copy(points = v.filter { ch -> ch.isDigit() }.take(3)) }
                        }
                    },
                    enabled = !st.done,
                    label = { Text("Pts") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.width(76.dp)
                )
                if (!st.done && stages.size > 1) {
                    IconButton(
                        onClick = { stages = stages.toMutableList().also { it.removeAt(idx) } },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Remove stage", tint = p.danger)
                    }
                }
            }
        }

        if (stages.size < PupLimits.GOAL_STAGES) {
            OutlinedButton(
                onClick = { stages = stages + MutableGoalStage(null, "", "10", false) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Add stage")
            }
        }

        if (errorMsg != null) {
            Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    val inputs = stages.map {
                        Validation.GoalStageInput(it.id, it.title, it.points.toIntOrNull() ?: 0)
                    }
                    errorMsg = vm.saveGoal(editing?.id, title, emoji, details, inputs)
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("save_goal_button")
            ) {
                Text("Save")
            }
        }
    }
}
