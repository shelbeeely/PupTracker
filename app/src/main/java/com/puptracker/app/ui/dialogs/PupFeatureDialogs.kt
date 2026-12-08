package com.puptracker.app.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puptracker.app.core.*
import com.puptracker.app.ui.PupDialog
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.theme.LocalPupPalette

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LetterEditorDialog(
    editing: SealedLetter?,
    state: PupState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val goals = remember(state.goals) { state.goals.filter { !it.deleted } }
    var title by remember(editing) { mutableStateOf(editing?.title ?: "") }
    var body by remember(editing) { mutableStateOf(editing?.body ?: "") }
    var unlockByGoal by remember(editing) { mutableStateOf((editing?.goalId ?: "").isNotEmpty()) }
    var opensAt by remember(editing) {
        mutableStateOf(
            editing?.opensAt?.ifEmpty {
                DateRecurrence.formatLocal(System.currentTimeMillis() + 7 * PupConstants.DAY_MS)
            } ?: DateRecurrence.formatLocal(System.currentTimeMillis() + 7 * PupConstants.DAY_MS)
        )
    }
    var goalId by remember(editing) { mutableStateOf(editing?.goalId?.ifEmpty { goals.firstOrNull()?.id ?: "" } ?: (goals.firstOrNull()?.id ?: "")) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = if (editing == null) "Seal a letter" else "Edit sealed letter",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= PupLimits.LETTER_TITLE) title = it },
            label = { Text("Subject (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = body,
            onValueChange = { if (it.length <= PupLimits.LETTER_BODY) body = it; errorMsg = null },
            label = { Text("Letter message") },
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth().testTag("letter_body_input")
        )

        Text("Opens when", style = MaterialTheme.typography.titleSmall, color = p.ink)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !unlockByGoal,
                onClick = { unlockByGoal = false },
                label = { Text("On a date") },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = unlockByGoal,
                onClick = { if (goals.isNotEmpty()) unlockByGoal = true },
                enabled = goals.isNotEmpty(),
                label = { Text("When goal finishes") },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        if (!unlockByGoal) {
            OutlinedTextField(
                value = opensAt,
                onValueChange = { opensAt = it; errorMsg = null },
                label = { Text("Opens at (YYYY-MM-DDTHH:MM)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            ) {
                AssistChip(
                    onClick = { opensAt = DateRecurrence.formatLocal(System.currentTimeMillis() + PupConstants.DAY_MS) },
                    label = { Text("+1 day") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
                AssistChip(
                    onClick = { opensAt = DateRecurrence.formatLocal(System.currentTimeMillis() + 7 * PupConstants.DAY_MS) },
                    label = { Text("+1 week") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
                AssistChip(
                    onClick = { opensAt = DateRecurrence.formatLocal(System.currentTimeMillis() + PupConstants.MONTH_MS) },
                    label = { Text("+1 month") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                goals.forEach { g ->
                    FilterChip(
                        selected = goalId == g.id,
                        onClick = { goalId = g.id },
                        label = { Text("${g.emoji} ${g.title}") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )
                }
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
                    errorMsg = vm.saveLetter(
                        editing?.id,
                        title,
                        body,
                        if (!unlockByGoal) opensAt.trim() else "",
                        if (unlockByGoal) goalId else ""
                    )
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("seal_letter_button")
            ) {
                Text("Seal letter")
            }
        }
    }
}

@Composable
fun LetterReaderDialog(
    letter: SealedLetter,
    state: PupState,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val from = if (letter.by == state.deviceId) "You" else PupCore.memberNameOf(state, letter.by)
    FormDialogCard(
        title = letter.title.ifEmpty { "💌 Sealed letter" },
        onDismiss = onDismiss
    ) {
        Text(
            "From $from • written ${DateRecurrence.fmtDateLong(letter.at)}",
            style = MaterialTheme.typography.labelMedium,
            color = p.muted
        )
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = p.panelElevated,
            border = BorderStroke(1.dp, p.line),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                letter.body,
                style = MaterialTheme.typography.bodyLarge,
                color = p.ink,
                modifier = Modifier.padding(16.dp)
            )
        }
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Close")
        }
    }
}

@Composable
fun ReviewWizardDialog(
    state: PupState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val due = remember(state.agreements, state.reviewPlan) {
        PupCoreFeatures.agreementsToReview(state, state.deviceId, System.currentTimeMillis())
    }
    FormDialogCard(
        title = "Agreement review",
        onDismiss = onDismiss
    ) {
        if (due.isEmpty()) {
            Text("All agreements are up to date!", style = MaterialTheme.typography.bodyLarge, color = p.mint)
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
                Text("Done")
            }
        } else {
            val ag = due.first()
            Text("${due.size} remaining to look over", style = MaterialTheme.typography.labelMedium, color = p.accent)
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = p.panelElevated,
                border = BorderStroke(1.dp, p.line),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${ag.kind.uppercase()} • ${ag.title}", style = MaterialTheme.typography.titleMedium, color = p.ink)
                    if (ag.details.isNotEmpty()) Text(ag.details, style = MaterialTheme.typography.bodyMedium, color = p.muted)
                    if (ag.points > 0) Text("${ag.points} pts", style = MaterialTheme.typography.labelMedium, color = p.gold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { vm.respondAgreement(ag.id, false) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) { Text("Withdraw", color = p.danger) }
                if (PupCoreFeatures.canEditAgreement(ag, state.deviceId)) {
                    OutlinedButton(
                        onClick = { vm.openDialog(PupDialog.AgreementEditor(ag, ag.kind)) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) { Text("Edit") }
                }
                Button(
                    onClick = { vm.keepAgreement(ag.id) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("review_keep_button")
                ) { Text("Still fits") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RequestComposerDialog(
    preselectedReward: PupReward?,
    state: PupState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val rewards = remember(state.rewards) { state.rewards.filter { !it.deleted } }
    var kind by remember(preselectedReward) {
        mutableStateOf(if (preselectedReward != null) "reward" else "attention")
    }
    var selectedRewardId by remember(preselectedReward, rewards) {
        mutableStateOf(preselectedReward?.id ?: rewards.firstOrNull()?.id ?: "")
    }
    var text by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = "Ask partner",
        onDismiss = onDismiss
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PupConstants.REQUEST_KINDS.forEach { k ->
                FilterChip(
                    selected = kind == k,
                    onClick = { kind = k; errorMsg = null },
                    label = { Text(k.replaceFirstChar { it.uppercase() }) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        if (kind == "reward") {
            if (rewards.isEmpty()) {
                Text("No rewards available to request yet.", style = MaterialTheme.typography.bodySmall, color = p.muted)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rewards.forEach { rw ->
                        FilterChip(
                            selected = selectedRewardId == rw.id,
                            onClick = { selectedRewardId = rw.id; errorMsg = null },
                            label = { Text("${rw.emoji} ${rw.title} (${rw.cost} pts)") },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }
            }
        }

        OutlinedTextField(
            value = text,
            onValueChange = { if (it.length <= PupLimits.REQUEST_TEXT) text = it; errorMsg = null },
            label = { Text(if (kind == "attention" || kind == "reward") "Note (optional)" else "What are you asking?") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("request_text_input")
        )

        if (errorMsg != null) {
            Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                Text("Cancel")
            }
            Button(
                onClick = { errorMsg = vm.sendRequest(kind, selectedRewardId, text) },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("send_request_button")
            ) {
                Text("Send")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PraiseComposerDialog(
    clickMode: Boolean,
    state: PupState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val r = remember(state) { PupCore.roles(state) }
    val canBonus = r.mode != "owner-pup" || r.owner == state.deviceId
    val canClick = PupCoreFeatures.canClick(state).isEmpty()

    var emoji by remember { mutableStateOf(PupConstants.NOTE_EMOJI[0]) }
    var text by remember { mutableStateOf("") }
    var bonusText by remember { mutableStateOf("0") }
    var clicks by remember(clickMode) { mutableIntStateOf(if (clickMode && canClick) 1 else 0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = if (clickMode) "Click & praise" else "Send a kind note",
        onDismiss = onDismiss
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PupConstants.NOTE_EMOJI.forEach { e ->
                FilterChip(
                    selected = emoji == e,
                    onClick = { emoji = e },
                    label = { Text(e, fontSize = 18.sp) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        OutlinedTextField(
            value = text,
            onValueChange = { if (it.length <= PupLimits.NOTE_TEXT) text = it; errorMsg = null },
            label = { Text("Kind words") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("praise_note_input")
        )

        if (canBonus) {
            OutlinedTextField(
                value = bonusText,
                onValueChange = { bonusText = it.filter { ch -> ch.isDigit() }.take(2); errorMsg = null },
                label = { Text("Bonus points (0–${PupLimits.PRAISE_MAX})") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (canClick) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Clicker count ($clicks)", style = MaterialTheme.typography.bodyMedium, color = p.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { if (clicks > 0) clicks-- }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("−") }
                    OutlinedButton(onClick = { if (clicks < PupLimits.CLICKS) clicks++ }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("+") }
                }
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
                    val bonus = if (canBonus) (bonusText.toIntOrNull() ?: 0) else 0
                    errorMsg = vm.sendPraiseNote(text, emoji, bonus, clicks)
                },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("send_praise_button")
            ) {
                Text("Send")
            }
        }
    }
}

@Composable
fun GiveConsequenceDialog(
    state: PupState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val now = System.currentTimeMillis()
    val options = remember(state.agreements) {
        state.agreements.filter {
            !it.deleted && it.kind == "consequence" && PupCoreFeatures.agreementStatus(state, it, now).active
        }
    }
    var selectedId by remember(options) { mutableStateOf(options.firstOrNull()?.id ?: "") }
    var reason by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = "Give agreed consequence",
        onDismiss = onDismiss
    ) {
        if (options.isEmpty()) {
            Text("No mutually agreed consequences yet. Add and agree on one in Agreements first.", color = p.muted)
        } else {
            options.forEach { ag ->
                FilterChip(
                    selected = selectedId == ag.id,
                    onClick = { selectedId = ag.id; errorMsg = null },
                    label = { Text("${ag.title}${if (ag.points > 0) " (−${ag.points} pts)" else ""}") },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                )
            }
            OutlinedTextField(
                value = reason,
                onValueChange = { if (it.length <= PupLimits.CONSEQUENCE_REASON) reason = it; errorMsg = null },
                label = { Text("Reason (optional)") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (errorMsg != null) Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) { Text("Cancel") }
            if (options.isNotEmpty()) {
                Button(
                    onClick = { errorMsg = vm.giveConsequence(selectedId, reason) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) { Text("Send") }
            }
        }
    }
}

@Composable
fun DeductPointsDialog(
    state: PupState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    val now = System.currentTimeMillis()
    val options = remember(state.agreements) {
        state.agreements.filter {
            !it.deleted && it.kind == "deduction" && PupCoreFeatures.agreementStatus(state, it, now).active
        }
    }
    var selectedId by remember(options) { mutableStateOf(options.firstOrNull()?.id ?: "") }
    val selected = options.find { it.id == selectedId }
    var pointsText by remember(selected) { mutableStateOf((selected?.points ?: 1).coerceAtMost(5).toString()) }
    var reason by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialogCard(
        title = "Deduct points",
        onDismiss = onDismiss
    ) {
        if (options.isEmpty()) {
            Text("No mutually agreed deduction allowances yet.", color = p.muted)
        } else {
            options.forEach { ag ->
                FilterChip(
                    selected = selectedId == ag.id,
                    onClick = { selectedId = ag.id; errorMsg = null },
                    label = { Text("${ag.title} (up to ${ag.points} pts)") },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                )
            }
            OutlinedTextField(
                value = pointsText,
                onValueChange = { pointsText = it.filter { ch -> ch.isDigit() }.take(2); errorMsg = null },
                label = { Text("Points to deduct (1–${selected?.points ?: PupLimits.PENALTY_MAX})") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = reason,
                onValueChange = { if (it.length <= PupLimits.CONSEQUENCE_REASON) reason = it; errorMsg = null },
                label = { Text("Reason") },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (errorMsg != null) Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = p.danger)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) { Text("Cancel") }
            if (options.isNotEmpty()) {
                Button(
                    onClick = { errorMsg = vm.deductPoints(selectedId, pointsText.toIntOrNull() ?: 0, reason) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) { Text("Deduct") }
            }
        }
    }
}

@Composable
fun ResetConfirmDialog(
    ui: PupUiState,
    vm: PupViewModel,
    onDismiss: () -> Unit
) {
    val p = LocalPupPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.panel,
        titleContentColor = p.ink,
        textContentColor = p.muted,
        title = { Text("Reset everything?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This erases all tasks, points, routines, agreements, check-ins, sealed letters, and paired devices on this phone (${ui.book.rels.size} relationship(s)). Make a backup first if you might want them later."
            )
        },
        confirmButton = {
            Button(
                onClick = { vm.resetEverything() },
                colors = ButtonDefaults.buttonColors(containerColor = p.checkinRed, contentColor = p.ink),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("confirm_reset_button")
            ) {
                Text("Erase everything")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                Text("Keep data")
            }
        }
    )
}
