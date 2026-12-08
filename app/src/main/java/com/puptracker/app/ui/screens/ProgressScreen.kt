package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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

@OptIn(ExperimentalLayoutApi::class)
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
                ExtendedFloatingActionButton(
                    onClick = { vm.openDialog(PupDialog.GoalEditor(null)) },
                    containerColor = p.accent,
                    contentColor = p.accentInk,
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text("Add goal") },
                    modifier = Modifier.testTag("add_goal_fab")
                )
            }
        },
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, innerPadding.calculateBottomPadding() + 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "metrics_grid") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricTile("Points balance", "${summary.balance}", p.gold, Modifier.weight(1f))
                        MetricTile("Completed total", "${summary.completedTotal}", p.mint, Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        MetricTile("Current streak", "${summary.streak.current} days", p.accent, Modifier.weight(1f))
                        MetricTile("Best streak", "${summary.streak.best} days", p.ink, Modifier.weight(1f))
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
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text("Last 7 days", style = MaterialTheme.typography.titleMedium, color = p.ink)
                            Text("${summary.week.count} done • +${summary.week.points} pts", style = MaterialTheme.typography.labelMedium, color = p.accent)
                        }
                        val days = summary.week.days
                        val maxCount = (days.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(100.dp)
                        ) {
                            if (days.isEmpty()) return@Canvas
                            val slotW = size.width / days.size
                            val barW = slotW * 0.56f
                            days.forEachIndexed { idx, d ->
                                val ratio = d.count.toFloat() / maxCount
                                val barH = (size.height - 8f) * ratio.coerceIn(0.06f, 1f)
                                val x = idx * slotW + (slotW - barW) / 2f
                                val y = size.height - barH
                                drawRoundRect(
                                    color = if (d.count > 0) p.accent else p.line,
                                    topLeft = Offset(x, y),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(10f, 10f)
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.SpaceAround, modifier = Modifier.fillMaxWidth()) {
                            days.forEach { d ->
                                Text(d.key.takeLast(2), style = MaterialTheme.typography.labelSmall, color = p.muted)
                            }
                        }
                    }
                }
            }

            item(key = "badges_h") { SectionHeader("Badges & trophies") }
            item(key = "badges_grid") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    badges.forEach { b ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (b.earned) p.accent.copy(alpha = 0.16f) else p.panel,
                            border = BorderStroke(1.dp, if (b.earned) p.accent else p.line),
                            modifier = Modifier.widthIn(min = 148.dp, max = 220.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(b.emoji, fontSize = 22.sp)
                                Column {
                                    Text(b.name, style = MaterialTheme.typography.titleSmall, color = if (b.earned) p.ink else p.muted)
                                    Text(b.hint, style = MaterialTheme.typography.labelSmall, color = p.muted)
                                }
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
                    EmptyCard("🎯", "No training goals yet", "Break longer skills into encouraging stages.")
                }
            } else {
                items(goals, key = { "gl-${it.id}" }) { goal ->
                    val doneCount = goal.stages.count { it.doneAt > 0L }
                    val finished = PupCoreFeatures.goalFinished(goal)
                    val nextStage = goal.stages.firstOrNull { it.doneAt == 0L }
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, if (finished) p.mint else p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(goal.emoji, fontSize = 24.sp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(goal.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
                                    Text("$doneCount / ${goal.stages.size} stages", style = MaterialTheme.typography.bodySmall, color = p.muted)
                                }
                                if (canManage) {
                                    IconButton(onClick = { vm.openDialog(PupDialog.GoalEditor(goal)) }, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "Edit goal", tint = p.muted)
                                    }
                                    IconButton(onClick = { vm.deleteGoal(goal.id) }, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete goal", tint = p.danger)
                                    }
                                }
                            }
                            LinearProgressIndicator(
                                progress = { if (goal.stages.isNotEmpty()) doneCount.toFloat() / goal.stages.size else 1f },
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(999.dp)),
                                color = if (finished) p.mint else p.accent,
                                trackColor = p.line
                            )
                            if (nextStage != null) {
                                Text("Next stage: ${nextStage.title}${if (nextStage.points > 0) " (+${nextStage.points} pts)" else ""}", style = MaterialTheme.typography.bodySmall, color = p.accent)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (canMarkGoal && !finished) {
                                    Button(onClick = { vm.markGoalStage(goal.id) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                                        Text("Mark stage done")
                                    }
                                }
                                if (canMarkGoal && doneCount > 0) {
                                    OutlinedButton(onClick = { vm.undoGoalStage(goal.id) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                                        Text("Undo")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "activity_h") { SectionHeader("Recent activity (${activity.size})") }
            if (activity.isEmpty()) {
                item(key = "act_empty") {
                    EmptyCard("📘", "No recent activity", "Completed tasks, check-ins, and milestones appear here.")
                }
            } else {
                items(activity, key = { "ac-${it.id}" }) { act ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${act.type.replace('-', ' ')}${if (act.text.isNotEmpty()) ": ${act.text}" else ""}", style = MaterialTheme.typography.bodyMedium, color = p.ink)
                                Text(PupCore.memberNameOf(st, act.by), style = MaterialTheme.typography.labelSmall, color = p.muted)
                            }
                            Text(DateRecurrence.fmtWhen(act.at, now), style = MaterialTheme.typography.labelSmall, color = p.muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.panel,
        border = BorderStroke(1.dp, p.line),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = p.muted)
            Text(value, style = MaterialTheme.typography.headlineSmall, color = color)
        }
    }
}
