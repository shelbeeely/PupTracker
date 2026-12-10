package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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

@Composable
fun ProgressScreen(
    ui: PupUiState,
    vm: PupViewModel,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val st = ui.state
    val now = System.currentTimeMillis()
    val summary = remember(st) { LedgerProgress.summary(st, now) }
    val badges = remember(st) { LedgerProgress.badges(st, now) }
    val goals = remember(st) { st.goals.filter { !it.deleted }.sortedBy { PupCoreFeatures.goalFinished(it) } }
    val activity = remember(st) { LedgerProgress.recentActivity(st, now).take(40) }
    val canManage = remember(st) { PupCore.canManage(st, st.deviceId) }
    val canMarkGoal = remember(st) { PupCoreFeatures.canMarkGoal(st, st.deviceId) }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            if (canManage) {
                FloatingActionButton(
                    onClick = { vm.openDialog(PupDialog.GoalEditor(null)) },
                    shape = RoundedCornerShape(12.dp),
                    containerColor = p.accent,
                    contentColor = p.accentInk,
                    modifier = Modifier.testTag("add_goal_fab")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add goal")
                }
            }
        },
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, innerPadding.calculateBottomPadding() + 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "metrics_grid") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            MetricLedgerCell("Points balance", "${summary.balance}", p.gold, Modifier.weight(1f))
                            VerticalDivider(color = p.line)
                            MetricLedgerCell("Completed", "${summary.completedTotal}", p.mint, Modifier.weight(1f))
                        }
                        HorizontalDivider(color = p.line)
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            MetricLedgerCell("Current streak", "${summary.streak.current}d", p.accent, Modifier.weight(1f))
                            VerticalDivider(color = p.line)
                            MetricLedgerCell("Best streak", "${summary.streak.best}d", p.ink, Modifier.weight(1f))
                        }
                    }
                }
            }

            item(key = "weekly_chart") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Last 7 days", style = MaterialTheme.typography.titleSmall, color = p.ink)
                            Text("${summary.week.count} done · +${summary.week.points} pts", style = PupType.monoSmall, color = p.accent)
                        }
                        val days = summary.week.days
                        val maxCount = (days.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(88.dp)
                        ) {
                            if (days.isEmpty()) return@Canvas
                            val slotW = size.width / days.size
                            val barW = (slotW * 0.44f).coerceAtMost(28.dp.toPx())
                            drawLine(
                                color = p.line,
                                start = Offset(0f, size.height - 1f),
                                end = Offset(size.width, size.height - 1f),
                                strokeWidth = 1.dp.toPx()
                            )
                            days.forEachIndexed { idx, d ->
                                val ratio = d.count.toFloat() / maxCount
                                val barH = ((size.height - 6f) * ratio).coerceAtLeast(if (d.count > 0) 8f else 3f)
                                val x = idx * slotW + (slotW - barW) / 2f
                                val y = size.height - barH - 1f
                                drawRoundRect(
                                    color = if (d.count > 0) p.accent else p.line,
                                    topLeft = Offset(x, y),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(4f, 4f)
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.SpaceAround, modifier = Modifier.fillMaxWidth()) {
                            days.forEach { d ->
                                Text(d.key.takeLast(2), style = PupType.monoSmall, color = p.muted)
                            }
                        }
                    }
                }
            }

            item(key = "badges_h") { SectionHeader("Trophies & milestones") }
            item(key = "badges_table") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        badges.forEachIndexed { idx, b ->
                            if (idx > 0) HorizontalDivider(color = p.line)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = if (b.earned) Icons.Rounded.EmojiEvents else Icons.Rounded.MilitaryTech,
                                    contentDescription = null,
                                    tint = if (b.earned) p.gold else p.line,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(b.name, style = MaterialTheme.typography.titleSmall, color = if (b.earned) p.ink else p.muted)
                                    Text(b.hint, style = MaterialTheme.typography.bodySmall, color = p.muted)
                                }
                                Text(
                                    text = if (b.earned) "Earned" else "Locked",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (b.earned) p.mint else p.muted
                                )
                            }
                        }
                    }
                }
            }

            item(key = "goals_h") {
                SectionHeader("Training goals (${goals.size})", "Multi-stage skills with milestone rewards")
            }
            if (goals.isEmpty()) {
                item(key = "goals_empty") {
                    EmptyCard(
                        icon = Icons.Rounded.Flag,
                        title = "No training goals yet",
                        subtitle = "Break longer skills into progressive stages."
                    )
                }
            } else {
                item(key = "goals_list") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            goals.forEachIndexed { idx, goal ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                val doneCount = goal.stages.count { it.doneAt > 0L }
                                val finished = PupCoreFeatures.goalFinished(goal)
                                val nextStage = goal.stages.firstOrNull { it.doneAt == 0L }
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .background(p.panelElevated, MaterialTheme.shapes.small),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(goal.emoji)
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(goal.title, style = MaterialTheme.typography.titleSmall, color = p.ink)
                                            Text("$doneCount / ${goal.stages.size} stages", style = PupType.monoSmall, color = p.muted)
                                        }
                                        if (canManage) {
                                            IconButton(onClick = { vm.openDialog(PupDialog.GoalEditor(goal)) }, modifier = Modifier.size(40.dp)) {
                                                Icon(Icons.Rounded.Edit, contentDescription = "Edit goal", tint = p.muted, modifier = Modifier.size(18.dp))
                                            }
                                            IconButton(onClick = { vm.deleteGoal(goal.id) }, modifier = Modifier.size(40.dp)) {
                                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete goal", tint = p.danger, modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }
                                    LinearProgressIndicator(
                                        progress = { if (goal.stages.isNotEmpty()) doneCount.toFloat() / goal.stages.size else 1f },
                                        modifier = Modifier.fillMaxWidth().height(4.dp),
                                        color = if (finished) p.mint else p.accent,
                                        trackColor = p.line
                                    )
                                    if (nextStage != null) {
                                        Text(
                                            "Next: ${nextStage.title}${if (nextStage.points > 0) " (+${nextStage.points} pts)" else ""}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = p.accent
                                        )
                                    }
                                    if (canMarkGoal && (!finished || doneCount > 0)) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (!finished) {
                                                Button(
                                                    onClick = { vm.markGoalStage(goal.id) },
                                                    shape = MaterialTheme.shapes.small,
                                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                                ) {
                                                    Text("Mark stage done")
                                                }
                                            }
                                            if (doneCount > 0) {
                                                OutlinedButton(
                                                    onClick = { vm.undoGoalStage(goal.id) },
                                                    shape = MaterialTheme.shapes.small,
                                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                                ) {
                                                    Text("Undo")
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

            item(key = "activity_h") { SectionHeader("Activity ledger (${activity.size})") }
            if (activity.isEmpty()) {
                item(key = "act_empty") {
                    EmptyCard(
                        icon = Icons.Rounded.History,
                        title = "No recent activity",
                        subtitle = "Completed tasks, check-ins, and milestones appear here."
                    )
                }
            } else {
                item(key = "activity_table") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            activity.forEachIndexed { idx, act ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "${act.type.replace('-', ' ')}${if (act.text.isNotEmpty()) ": ${act.text}" else ""}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = p.ink
                                        )
                                        Text(PupCore.memberNameOf(st, act.by), style = MaterialTheme.typography.labelSmall, color = p.muted)
                                    }
                                    Text(DateRecurrence.fmtWhen(act.at, now), style = PupType.monoSmall, color = p.muted)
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
private fun MetricLedgerCell(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    val p = LocalPupPalette.current
    Column(
        modifier = modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = p.muted)
        Text(value, style = PupType.monoLarge, color = color)
    }
}
