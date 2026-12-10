package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.puptracker.app.core.*
import com.puptracker.app.ui.*
import com.puptracker.app.ui.components.*
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.PupType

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
        containerColor = Color.Transparent,
        floatingActionButton = {
            if (canManage) {
                FloatingActionButton(
                    onClick = { vm.openDialog(PupDialog.TaskEditor(null)) },
                    shape = RoundedCornerShape(12.dp),
                    containerColor = p.accent,
                    contentColor = p.accentInk,
                    modifier = Modifier.testTag("add_task_fab")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add task")
                }
            }
        },
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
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
                ClickerAndNoteBar(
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
                    SectionHeader("Proof to review", "Handed in by your partner")
                }
                item(key = "proof_review_list") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            pendingProofs.forEachIndexed { idx, sub ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                ProofReviewRow(
                                    submission = sub,
                                    senderName = PupCore.memberNameOf(st, sub.by),
                                    onClick = { vm.openDialog(PupDialog.ProofReview(sub)) }
                                )
                            }
                        }
                    }
                }
            }

            item(key = "routines_header") {
                SectionHeader(
                    title = "Routines",
                    subtitle = "Scheduled checklists with streak bonuses",
                    actionText = if (canManage) "+ New routine" else null,
                    onAction = if (canManage) ({ vm.openDialog(PupDialog.RoutineEditor(null)) }) else null
                )
            }

            if (board.isEmpty()) {
                item(key = "routines_empty") {
                    EmptyCard(
                        icon = Icons.Rounded.Repeat,
                        title = "No routines yet",
                        subtitle = if (canManage) "Group repeated daily steps into a routine." else "Routines added by your partner appear here."
                    )
                }
            } else {
                items(board, key = { "rt-${it.routine.id}" }) { entry ->
                    RoutineLedgerCard(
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
                    subtitle = "Complete directly or attach required proof"
                )
            }

            if (vis.open.isEmpty()) {
                item(key = "open_empty") {
                    EmptyCard(
                        icon = Icons.Rounded.DoneAll,
                        title = "All caught up",
                        subtitle = "No open tasks due right now."
                    )
                }
            } else {
                item(key = "open_tasks_ledger") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            vis.open.forEachIndexed { idx, task ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                TaskRow(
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
                    }
                }
            }

            if (vis.missed.isNotEmpty()) {
                item(key = "missed_header") {
                    SectionHeader(
                        title = "Missed (${vis.missed.size})",
                        subtitle = "Past deadline tasks awaiting forgiveness"
                    )
                }
                item(key = "missed_tasks_ledger") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.danger.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            vis.missed.forEachIndexed { idx, task ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                TaskRow(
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
                    }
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
                    item(key = "done_tasks_ledger") {
                        val slice = vis.done.take(30)
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = p.panel,
                            border = BorderStroke(1.dp, p.line),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                slice.forEachIndexed { idx, task ->
                                    if (idx > 0) HorizontalDivider(color = p.line)
                                    TaskRow(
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
        }
    }
}

@Composable
private fun ClickerAndNoteBar(
    canClickPartner: Boolean,
    partnerName: String,
    selfClickCheck: SelfClickCheck,
    onClickPartner: () -> Unit,
    onSelfClick: () -> Unit,
    onOpenNote: () -> Unit
) {
    val p = LocalPupPalette.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (canClickPartner) {
            Button(
                onClick = onClickPartner,
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentInk),
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("click_partner_button")
            ) {
                Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Click $partnerName")
            }
        } else {
            OutlinedButton(
                onClick = onSelfClick,
                enabled = selfClickCheck.ok,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("self_click_button")
            ) {
                Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                val costLabel = if (selfClickCheck.cost > 0) " (${selfClickCheck.cost} pts)" else ""
                Text("Self-click$costLabel")
            }
        }
        OutlinedButton(
            onClick = onOpenNote,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("send_note_quick_button")
        ) {
            Icon(Icons.Rounded.EditNote, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Note")
        }
    }
}

@Composable
private fun ProofReviewRow(
    submission: ProofSubmission,
    senderName: String,
    onClick: () -> Unit
) {
    val p = LocalPupPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("review_proof_${submission.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = p.accent, modifier = Modifier.size(20.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(submission.title, style = MaterialTheme.typography.titleSmall, color = p.ink)
            Text("Handed in by $senderName · tap to inspect", style = MaterialTheme.typography.bodySmall, color = p.muted)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = "Open review", tint = p.accent)
    }
}

@Composable
private fun RoutineLedgerCard(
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
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(p.panelElevated, MaterialTheme.shapes.small),
                    contentAlignment = Alignment.Center
                ) {
                    Text(r.emoji)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "${DateRecurrence.daysLabel(r.days)} · by ${DateRecurrence.fmtTime(r.by)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = p.muted
                        )
                        if (entry.streak.current > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                Icon(Icons.Rounded.LocalFireDepartment, contentDescription = null, tint = p.gold, modifier = Modifier.size(13.dp))
                                Text("${entry.streak.current}d", style = PupType.monoSmall, color = p.gold)
                            }
                        }
                    }
                }
                if (canManage) {
                    IconButton(onClick = onEditRoutine, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Edit routine", tint = p.muted, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onDeleteRoutine, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete routine", tint = p.danger, modifier = Modifier.size(18.dp))
                    }
                }
            }

            HorizontalDivider(color = p.line)

            if (!entry.today) {
                Text(
                    if (r.active) "Not scheduled for today" else "Routine is paused",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            } else {
                entry.steps.forEachIndexed { idx, stepTask ->
                    if (idx > 0) HorizontalDivider(color = p.line.copy(alpha = 0.6f))
                    val done = entry.folded.done.containsKey(stepTask.id)
                    val pending = PupCore.pendingSubmission(state, stepTask.id)
                    val reviewable = pending?.takeIf { PupCore.canReviewProof(state, it, state.deviceId) }
                    val needProof = PupCore.needsProof(stepTask) && !PupCore.canSkipProof(state, state.deviceId)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = stepTask.title,
                            style = MaterialTheme.typography.bodyMedium,
                            textDecoration = if (done) TextDecoration.LineThrough else null,
                            color = if (done) p.muted else p.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (stepTask.points > 0) {
                            Text("+${stepTask.points}", style = PupType.monoSmall, color = p.gold)
                        }
                        when {
                            done -> TextButton(onClick = { onReopenStep(stepTask) }, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) {
                                Text("Undo")
                            }
                            reviewable != null -> FilledTonalButton(
                                onClick = { onReviewProof(reviewable) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) {
                                Text("Review")
                            }
                            pending != null -> TextButton(onClick = { onWithdrawProof(pending.id) }, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) {
                                Icon(Icons.Rounded.HourglassEmpty, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Waiting")
                            }
                            needProof -> FilledTonalButton(
                                onClick = { onCompleteStep(stepTask) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) {
                                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Proof")
                            }
                            else -> OutlinedButton(
                                onClick = { onCompleteStep(stepTask) },
                                shape = MaterialTheme.shapes.small,
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = "Complete step", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskRow(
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
    val reviewable = pending?.takeIf { PupCore.canReviewProof(state, it, state.deviceId) }
    val needProof = PupCore.needsProof(task) && !PupCore.canSkipProof(state, state.deviceId)
    val canForgive = isMissed && LedgerProgress.canForgive(state, state.deviceId)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .testTag("task_card_${task.id}")
    ) {
        if (overdue || isMissed) {
            Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(p.danger))
        }
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isDone) p.muted else p.ink,
                        textDecoration = if (isDone) TextDecoration.LineThrough else null
                    )
                    val meta = buildString {
                        append(DateRecurrence.fmtDue(task.due, now))
                        if (task.points > 0) append(" · +${task.points} pts")
                        val rep = DateRecurrence.repeatLabel(task.repeat)
                        if (rep.isNotEmpty()) append(" · $rep")
                        val pl = PupCore.proofLabel(task.proof)
                        if (pl.isNotEmpty()) append(" · Proof: $pl")
                    }
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = if (overdue || isMissed) p.danger else p.muted)
                    if (task.note.isNotEmpty()) {
                        Text(task.note, style = MaterialTheme.typography.bodySmall, color = p.muted)
                    }
                }
                if (canManage && !isDone && !isMissed) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Edit task", tint = p.muted, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete task", tint = p.danger, modifier = Modifier.size(18.dp))
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    isDone -> OutlinedButton(
                        onClick = onReopen,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) { Text("Reopen") }
                    isMissed && canForgive -> FilledTonalButton(
                        onClick = onForgive,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) { Text("Forgive miss") }
                    reviewable != null -> Button(
                        onClick = { onReviewProof(reviewable) },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) {
                        Icon(Icons.Rounded.RateReview, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Review proof")
                    }
                    pending != null -> OutlinedButton(
                        onClick = { onWithdrawProof(pending.id) },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) {
                        Icon(Icons.Rounded.HourglassEmpty, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Waiting (Withdraw)")
                    }
                    needProof -> Button(
                        onClick = onComplete,
                        shape = MaterialTheme.shapes.small,
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentInk),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("hand_in_${task.id}")
                    ) {
                        Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Hand in")
                    }
                    !isMissed -> Button(
                        onClick = onComplete,
                        shape = MaterialTheme.shapes.small,
                        colors = ButtonDefaults.buttonColors(containerColor = p.mint, contentColor = p.accentInk),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("complete_task_${task.id}")
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Done")
                    }
                }
            }
        }
    }
}
