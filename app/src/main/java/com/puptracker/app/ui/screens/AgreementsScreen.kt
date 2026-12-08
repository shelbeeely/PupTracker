package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.puptracker.app.core.*
import com.puptracker.app.ui.PupDialog
import com.puptracker.app.ui.PupUiState
import com.puptracker.app.ui.PupViewModel
import com.puptracker.app.ui.components.EmptyCard
import com.puptracker.app.ui.components.SectionHeader
import com.puptracker.app.ui.pendingConsequencesForMe
import com.puptracker.app.ui.theme.LocalPupPalette

@Composable
fun AgreementsScreen(
    ui: PupUiState,
    vm: PupViewModel,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val st = ui.state
    val now = System.currentTimeMillis()
    val toReview = remember(st) { PupCoreFeatures.agreementsToReview(st, st.deviceId, now) }
    val pendingForMe = remember(st) { pendingConsequencesForMe(st) }
    val recentCons = remember(st) { st.consequences.filter { !it.deleted }.sortedByDescending { it.at }.take(10) }
    val liveAgreements = remember(st) { st.agreements.filter { !it.deleted } }
    val canGiveCons = remember(st) { PupCoreFeatures.canGiveConsequence(st, now) }
    val canDeduct = remember(st) { PupCoreFeatures.canDeduct(st, now) }
    val hasActiveCons = remember(st) { liveAgreements.any { it.kind == "consequence" && PupCoreFeatures.agreementStatus(st, it, now).active } }
    val hasActiveDeduct = remember(st) { liveAgreements.any { it.kind == "deduction" && PupCoreFeatures.agreementStatus(st, it, now).active } }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { vm.openDialog(PupDialog.AgreementEditor(null)) },
                containerColor = p.accent,
                contentColor = p.accentInk,
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text("Add agreement") },
                modifier = Modifier.testTag("add_agreement_fab")
            )
        },
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, innerPadding.calculateBottomPadding() + 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (toReview.isNotEmpty()) {
                item(key = "review_banner") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.accent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, p.accent),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.FactCheck, contentDescription = null, tint = p.accent)
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Time to review ${toReview.size} agreement${if (toReview.size == 1) "" else "s"}", style = MaterialTheme.typography.titleSmall, color = p.ink)
                                Text("Check in together on what still fits comfortably.", style = MaterialTheme.typography.bodySmall, color = p.muted)
                            }
                            Button(
                                onClick = { vm.openDialog(PupDialog.ReviewWizard) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("open_review_wizard")
                            ) {
                                Text("Review")
                            }
                        }
                    }
                }
            }

            item(key = "review_plan_card") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Check-in cadence for agreements", style = MaterialTheme.typography.titleSmall, color = p.ink)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1 to "Monthly", 3 to "Every 3 mo", 6 to "Every 6 mo", 0 to "Off").forEach { (m, lbl) ->
                                FilterChip(
                                    selected = st.reviewPlan.months == m,
                                    onClick = { vm.setReviewPlan(m) },
                                    label = { Text(lbl) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (st.partner != null) {
                item(key = "actions_bar") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = { vm.openDialog(PupDialog.GiveConsequence) },
                            enabled = canGiveCons.ok && hasActiveCons,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("give_consequence_button")
                        ) {
                            Text("⚖️ Consequence")
                        }
                        FilledTonalButton(
                            onClick = { vm.openDialog(PupDialog.DeductPoints) },
                            enabled = canDeduct.ok && hasActiveDeduct,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("deduct_points_button")
                        ) {
                            Text("➖ Deduct pts")
                        }
                    }
                }
            }

            if (pendingForMe.isNotEmpty()) {
                item(key = "cons_pending_h") { SectionHeader("Open consequences for you") }
                items(pendingForMe, key = { "cq-${it.id}" }) { q ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.gold.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, p.gold),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("⚖️ ${q.title}", style = MaterialTheme.typography.titleMedium, color = p.ink)
                            if (q.reason.isNotEmpty()) Text(q.reason, style = MaterialTheme.typography.bodySmall, color = p.muted)
                            if (q.points > 0) Text("Points: −${q.points}", style = MaterialTheme.typography.labelMedium, color = p.gold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (q.status == "pending") {
                                    Button(onClick = { vm.respondConsequence(q.id, "accept") }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Accept") }
                                } else {
                                    Button(onClick = { vm.respondConsequence(q.id, "done") }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Mark done") }
                                }
                                OutlinedButton(onClick = { vm.respondConsequence(q.id, "decline") }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text("Need to pause") }
                            }
                        }
                    }
                }
            }

            item(key = "agreements_h") {
                SectionHeader("Agreements (${liveAgreements.size})", "Rules, boundaries, limits, and aftercare with consent tracking")
            }

            if (liveAgreements.isEmpty()) {
                item(key = "agreements_empty") {
                    EmptyCard("📜", "No agreements yet", "Write shared rules, limits, aftercare notes, or missed-task allowances together.")
                }
            } else {
                items(liveAgreements, key = { "ag-${it.id}" }) { ag ->
                    val status = PupCoreFeatures.agreementStatus(st, ag, now)
                    val isShared = ag.kind in PupConstants.SHARED_KINDS
                    val myConsent = ag.consents[st.deviceId]
                    val iAgreed = myConsent?.v == ag.updatedAt && myConsent.yes
                    val canEdit = PupCoreFeatures.canEditAgreement(ag, st.deviceId)

                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, if (status.active) p.line else p.gold.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                AssistChip(onClick = {}, label = { Text(kindLabel(ag.kind)) })
                                Text(
                                    text = when {
                                        !isShared -> if (status.agreed.size >= PupCore.consentMembers(st).size) "Acknowledged" else "Personal boundary"
                                        status.active -> "✓ Both agreed"
                                        status.withdrawn.isNotEmpty() -> "Withdrawn"
                                        else -> "Waiting on partner"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (status.active) p.mint else p.gold
                                )
                            }
                            Text(ag.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
                            if (ag.details.isNotEmpty()) {
                                Text(ag.details, style = MaterialTheme.typography.bodySmall, color = p.muted)
                            }
                            if (ag.points > 0) {
                                Text("Points cap: ${ag.points} pts", style = MaterialTheme.typography.labelSmall, color = p.gold)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!iAgreed) {
                                    Button(onClick = { vm.respondAgreement(ag.id, true) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                                        Text(if (isShared) "Agree ✓" else "Acknowledge ✓")
                                    }
                                } else {
                                    OutlinedButton(onClick = { vm.respondAgreement(ag.id, false) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                                        Text("Withdraw")
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                if (canEdit) {
                                    IconButton(onClick = { vm.openDialog(PupDialog.AgreementEditor(ag)) }, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "Edit agreement", tint = p.muted)
                                    }
                                    IconButton(onClick = { vm.deleteAgreement(ag.id) }, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete agreement", tint = p.danger)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (recentCons.isNotEmpty()) {
                item(key = "cons_history_h") { SectionHeader("Consequence history") }
                items(recentCons, key = { "ch-${it.id}" }) { q ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = p.panelElevated,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${q.title} • ${q.status}", style = MaterialTheme.typography.titleSmall, color = p.ink)
                                if (q.reason.isNotEmpty()) Text(q.reason, style = MaterialTheme.typography.bodySmall, color = p.muted)
                            }
                            if (q.by == st.deviceId && (q.status == "pending" || q.status == "accepted")) {
                                TextButton(onClick = { vm.respondConsequence(q.id, "cancel") }) { Text("Cancel") }
                            } else if (q.by == st.deviceId) {
                                IconButton(onClick = { vm.deleteConsequence(q.id) }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = p.danger)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun kindLabel(kind: String): String = when (kind) {
    "rule" -> "📜 Rule"
    "consequence" -> "⚖️ Consequence"
    "deduction" -> "➖ Deduction"
    "selfclick" -> "🔔 Self-click"
    "missed" -> "⏰ Missed task"
    "limit" -> "🛑 Hard limit"
    "soft-limit" -> "⚠️ Soft limit"
    "aftercare" -> "🫂 Aftercare"
    else -> kind
}
