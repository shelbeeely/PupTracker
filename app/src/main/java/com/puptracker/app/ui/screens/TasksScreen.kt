package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.puptracker.app.core.*
import com.puptracker.app.ui.*
import com.puptracker.app.ui.components.*
import com.puptracker.app.ui.theme.LocalPupPalette

@Composable
fun TasksScreen(
    ui: PupUiState,
    vm: PupViewModel,
    onNavigateRewards: () -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val st = ui.state
    val now = System.currentTimeMillis()
    val vis = remember(st) { PupCore.visibleTasks(st) }
    val summary = remember(st) { LedgerProgress.summary(st, now) }
    val board = remember(st) { PupCore.routineBoard(st, now) }
    val pendingProofs = remember(st) { PupCore.proofToReview(st, st.deviceId) }
    val alert = remember(st) { partnerAlertCheckin(st, now) }
    val myLatestCheckin = remember(st) { PupCoreFeatures.latestCheckin(st, st.deviceId) }
    val canManage = remember(st) { PupCore.canManage(st, st.deviceId) }
    val canClickWhy = remember(st) { PupCoreFeatures.canClick(st) }
    val selfClickCheck = remember(st) { PupCoreFeatures.canSelfClick(st, now) }
    val pendingReqCount = remember(st) { pendingRequestsForMe(st).size }

    var showDone by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        floatingActionButton = {
            if (canManage) {
                ExtendedFloatingActionButton(
                    onClick = { vm.openDialog(PupDialog.TaskEditor(null)) },
                    containerColor = p.accent,
                    contentColor = p.accentInk,
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text("Add task") },
                    modifier = Modifier.testTag("add_task_fab")
                )
            }
        },
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 88.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (st.settings.paused) {
                item(key = "pause_banner") {
                    PauseBanner(onResume = { vm.toggleSelfPause() })
                }
            }
            if (alert != null && st.partner != null) {
                item(key = "partner_alert") {
                    PartnerAlertBanner(alert = alert, partnerName = PupCore.memberNameOf(st, st.partner!!.deviceId))
                }
            }

            item(key = "hero") {
                HeroProgressCard(
                    state = st,
                    summary = summary,
                    pendingProofsCount = pendingProofs.size,
                    pendingRequestsCount = pendingReqCount,
                    onTogglePause = { vm.toggleSelfPause() },
                    onJumpProofs = { pendingProofs.firstOrNull()?.let { vm.openDialog(PupDialog.ProofReview(it)) } },
                    onJumpRewards = onNavigateRewards
                )
            }

            item(key = "quick_checkin") {
                QuickCheckinRow(
                    latestColor = myLatestCheckin?.color,
                    onSelectColor = { vm.quickCheckin(it) }
                )
            }

            item(key = "clicker_bar") {
                ClickerAndNoteCard(
                    canClickPartner = st.partner != null && canClickWhy.isEmpty(),
                    partnerName = st.partner?.let { PupCore.memberNameOf(st, it.deviceId) } ?: "partner",
                    selfClickCheck = selfClickCheck,
                    onClickPartner = { vm.clickPartner(1) },
                    onSelfClick = { vm.selfClick() },
                    onOpenNote = { vm.openDialog(PupDialog.PraiseComposer(click = false)) }
                )
            }

            if (pendingProofs.isNotEmpty()) {
                item(key = "proof_review_header") {
                    SectionHeader(
                        title = "Proof to review",
                        subtitle = "Check what your partner handed in"
                    )
                }
                items(pendingProofs, key = { "pr-${it.id}" }) { sub ->
                    ProofReviewPromptCard(
                        submission = sub,
                        senderName = PupCore.memberNameOf(st, sub.by),
                        onClick = { vm.openDialog(PupDialog.ProofReview(sub)) }
                    )
                }
            }

            item(key = "routines_header") {
                SectionHeader(
                    title = "Routines",
                    subtitle = "Daily checklists with streak bonuses",
                    actionText = if (canManage) "+ New routine" else null,
                    onAction = if (canManage) ({ vm.openDialog(PupDialog.RoutineEditor(null)) }) else null
                )
            }

            if (board.isEmpty()) {
                item(key = "routines_empty") {
                    EmptyCard("🔁", "No routines yet", if (canManage) "Group repeated daily steps into a routine with streak bonuses." else "Routines added by your partner will appear here.")
                }
            } else {
                items(board, key = { "rt-${it.routine.id}" }) { entry ->
                    RoutineBoardCard(
                        entry = entry,
                        state = st,
                        canManage = canManage,
                        onCompleteStep = { vm.completeTask(it) },
                        onReopenStep = { vm.reopenTask(it.id) },
                        onWithdrawProof = { subId -> vm.withdrawProof(subId) },
                        onReviewProof = { sub -> vm.openDialog(PupDialog.ProofReview(sub)) },
                        onEditRoutine = { vm.openDialog(PupDialog.RoutineEditor(entry.routine)) },
                        onDeleteRoutine = { vm.deleteRoutine(entry.routine.id) }
                    )
                }
            }

            item(key = "open_tasks_header") {
                SectionHeader(
                    title = "Open tasks (${vis.open.size})",
                    subtitle = "Tap Done or hand in proof when finished"
                )
            }

            if (vis.open.isEmpty()) {
                item(key = "open_empty") {
                    EmptyCard("🐾", "All caught up!", "Nothing left on the open list right now.")
                }
            } else {
                items(vis.open, key = { "open-${it.id}" }) { task ->
                    TaskCard(
                        task = task,
                        state = st,
                        now = now,
                        canManage = canManage,
                        isDone = false,
                        isMissed = false,
                        onComplete = { vm.completeTask(task) },
                        onReopen = {},
                        onForgive = {},
                        onWithdrawProof = { vm.withdrawProof(it) },
                        onReviewProof = { vm.openDialog(PupDialog.ProofReview(it)) },
                        onEdit = { vm.openDialog(PupDialog.TaskEditor(task)) },
                        onDelete = { vm.deleteTask(task.id) }
                    )
                }
            }

            if (vis.missed.isNotEmpty()) {
                item(key = "missed_header") {
                    SectionHeader(
                        title = "Missed (${vis.missed.size})",
                        subtitle = "Locked tasks from past deadlines"
                    )
                }
                items(vis.missed, key = { "miss-${it.id}" }) { task ->
                    TaskCard(
                        task = task,
                        state = st,
                        now = now,
                        canManage = canManage,
                        isDone = false,
                        isMissed = true,
                        onComplete = {},
                        onReopen = {},
                        onForgive = { vm.forgiveMiss(task.id) },
                        onWithdrawProof = {},
                        onReviewProof = {},
                        onEdit = {},
                        onDelete = {}
                    )
                }
            }

            if (vis.done.isNotEmpty()) {
                item(key = "done_toggle") {
                    SectionHeader(
                        title = "Completed (${vis.done.size})",
                        actionText = if (showDone) "Hide" else "Show",
                        onAction = { showDone = !showDone }
                    )
                }
                if (showDone) {
                    items(vis.done.take(30), key = { "done-${it.id}" }) { task ->
                        TaskCard(
                            task = task,
                            state = st,
                            now = now,
                            canManage = canManage,
                            isDone = true,
                            isMissed = false,
                            onComplete = {},
                            onReopen = { vm.reopenTask(task.id) },
                            onForgive = {},
                            onWithdrawProof = {},
                            onReviewProof = {},
                            onEdit = {},
                            onDelete = {}
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ClickerAndNoteCard(
    canClickPartner: Boolean,
    partnerName: String,
    selfClickCheck: SelfClickCheck,
    onClickPartner: () -> Unit,
    onSelfClick: () -> Unit,
    onOpenNote: () -> Unit
) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (canClickPartner) {
                Button(
                    onClick = onClickPartner,
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentInk),
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("click_partner_button")
                ) {
                    Text("🔔 Click $partnerName")
                }
            } else {
                OutlinedButton(
                    onClick = onSelfClick,
                    enabled = selfClickCheck.ok,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("self_click_button")
                ) {
                    val costLabel = if (selfClickCheck.cost > 0) " (${selfClickCheck.cost} pts)" else ""
                    Text("🔔 Self-click$costLabel")
                }
            }
            FilledTonalButton(
                onClick = onOpenNote,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("send_note_quick_button")
            ) {
                Text("💖 Note")
            }
        }
    }
}

@Composable
private fun ProofReviewPromptCard(
    submission: ProofSubmission,
    senderName: String,
    onClick: () -> Unit
) {
    val p = LocalPupPalette.current
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = p.accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, p.accent),
        modifier = Modifier.fillMaxWidth().testTag("review_proof_${submission.id}")
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("📸", style = MaterialTheme.typography.headlineSmall)
            Column(modifier = Modifier.weight(1f)) {
                Text(submission.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
                Text("Handed in by $senderName • tap to review", style = MaterialTheme.typography.bodySmall, color = p.muted)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = "Open review", tint = p.accent)
        }
    }
}

@Composable
private fun RoutineBoardCard(
    entry: RoutineBoardEntry,
    state: PupState,
    canManage: Boolean,
    onCompleteStep: (PupTask) -> Unit,
    onReopenStep: (PupTask) -> Unit,
    onWithdrawProof: (String) -> Unit,
    onReviewProof: (ProofSubmission) -> Unit,
    onEditRoutine: () -> Unit,
    onDeleteRoutine: () -> Unit
) {
    val p = LocalPupPalette.current
    val r = entry.routine
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(r.emoji, style = MaterialTheme.typography.headlineSmall)
                Column(modifier = Modifier.weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
                    val meta = buildString {
                        append(DateRecurrence.daysLabel(r.days))
                        append(" • by ${DateRecurrence.fmtTime(r.by)}")
                        if (entry.streak.current > 0) append(" • 🔥 ${entry.streak.current}d streak")
                    }
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = p.muted)
                }
                if (canManage) {
                    IconButton(onClick = onEditRoutine, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Edit routine", tint = p.muted)
                    }
                    IconButton(onClick = onDeleteRoutine, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete routine", tint = p.danger)
                    }
                }
            }
            if (!entry.today) {
                Text(
                    if (r.active) "Not scheduled for today" else "Routine is paused",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted
                )
            } else {
                entry.steps.forEach { stepTask ->
                    val done = entry.folded.done.containsKey(stepTask.id)
                    val pending = PupCore.pendingSubmission(state, stepTask.id)
                    val canRev = pending != null && PupCore.canReviewProof(state, pending, state.deviceId)
                    val needProof = PupCore.needsProof(stepTask) && !PupCore.canSkipProof(state, state.deviceId)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stepTask.title,
                            style = MaterialTheme.typography.bodyMedium,
                            textDecoration = if (done) TextDecoration.LineThrough else null,
                            color = if (done) p.muted else p.ink,
                            modifier = Modifier.weight(1f)
                        )
                        if (stepTask.points > 0) {
                            Text("+${stepTask.points}", style = MaterialTheme.typography.labelMedium, color = p.gold)
                        }
                        when {
                            done -> TextButton(onClick = { onReopenStep(stepTask) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Undo") }
                            canRev && pending != null -> FilledTonalButton(onClick = { onReviewProof(pending) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Review") }
                            pending != null -> TextButton(onClick = { onWithdrawProof(pending.id) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("⏳ Waiting") }
                            needProof -> FilledTonalButton(onClick = { onCompleteStep(stepTask) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("📸 Proof") }
                            else -> FilledTonalButton(onClick = { onCompleteStep(stepTask) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("✓") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskCard(
    task: PupTask,
    state: PupState,
    now: Long,
    canManage: Boolean,
    isDone: Boolean,
    isMissed: Boolean,
    onComplete: () -> Unit,
    onReopen: () -> Unit,
    onForgive: () -> Unit,
    onWithdrawProof: (String) -> Unit,
    onReviewProof: (ProofSubmission) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val p = LocalPupPalette.current
    val dueMs = DateRecurrence.toMillis(task.due)
    val overdue = !isDone && !isMissed && dueMs != null && dueMs < now
    val pending = PupCore.pendingSubmission(state, task.id)
    val canRev = pending != null && PupCore.canReviewProof(state, pending, state.deviceId)
    val needProof = PupCore.needsProof(task) && !PupCore.canSkipProof(state, state.deviceId)
    val canForgive = isMissed && LedgerProgress.canForgive(state, state.deviceId)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, if (isMissed || overdue) p.danger.copy(alpha = 0.5f) else p.line),
        modifier = Modifier.fillMaxWidth().testTag("task_card_${task.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isDone) p.muted else p.ink,
                        textDecoration = if (isDone) TextDecoration.LineThrough else null
                    )
                    val meta = buildString {
                        append(DateRecurrence.fmtDue(task.due, now))
                        if (task.points > 0) append(" • +${task.points} pts")
                        val rep = DateRecurrence.repeatLabel(task.repeat)
                        if (rep.isNotEmpty()) append(" • $rep")
                        val pl = PupCore.proofLabel(task.proof)
                        if (pl.isNotEmpty()) append(" • Proof: $pl")
                    }
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = if (overdue || isMissed) p.danger else p.muted)
                    if (task.note.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(task.note, style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    isDone -> OutlinedButton(onClick = onReopen, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Reopen") }
                    isMissed && canForgive -> FilledTonalButton(onClick = onForgive, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Forgive miss") }
                    canRev && pending != null -> Button(onClick = { onReviewProof(pending) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Review proof 📸") }
                    pending != null -> OutlinedButton(onClick = { onWithdrawProof(pending.id) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("⏳ Waiting (Withdraw)") }
                    needProof -> Button(
                        onClick = onComplete,
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentInk),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("hand_in_${task.id}")
                    ) { Text("Hand in 📸") }
                    !isMissed -> Button(
                        onClick = onComplete,
                        colors = ButtonDefaults.buttonColors(containerColor = p.mint, contentColor = p.accentInk),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("complete_task_${task.id}")
                    ) { Text("✓ Done", fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.weight(1f))
                if (canManage && !isDone && !isMissed) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Edit task", tint = p.muted)
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete task", tint = p.danger)
                    }
                }
            }
        }
    }
}
