package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.*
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
import com.puptracker.app.ui.theme.PupType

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
            FloatingActionButton(
                onClick = { vm.openDialog(PupDialog.AgreementEditor(null)) },
                shape = RoundedCornerShape(12.dp),
                containerColor = p.accent,
                contentColor = p.accentInk,
                modifier = Modifier.testTag("add_agreement_fab")
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Add agreement")
            }
        },
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, innerPadding.calculateBottomPadding() + 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (toReview.isNotEmpty()) {
                item(key = "review_banner") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                            Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(p.accent))
                            Row(
                                modifier = Modifier.weight(1f).padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.FactCheck, contentDescription = null, tint = p.accent)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Review due for ${toReview.size} agreement${if (toReview.size == 1) "" else "s"}", style = MaterialTheme.typography.titleSmall, color = p.ink)
                                    Text("Confirm together what still fits comfortably.", style = MaterialTheme.typography.bodySmall, color = p.muted)
                                }
                                Button(
                                    onClick = { vm.openDialog(PupDialog.ReviewWizard) },
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("open_review_wizard")
                                ) {
                                    Text("Review")
                                }
                            }
                        }
                    }
                }
            }

            item(key = "review_plan_card") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Review cadence", style = MaterialTheme.typography.labelMedium, color = p.muted)
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            listOf(1 to "Monthly", 3 to "3 mo", 6 to "6 mo", 0 to "Off").forEachIndexed { idx, (m, lbl) ->
                                if (idx > 0) VerticalDivider(color = p.line)
                                val selected = st.reviewPlan.months == m
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 44.dp)
                                        .background(if (selected) p.accent.copy(alpha = 0.16f) else Color.Transparent)
                                        .clickable { vm.setReviewPlan(m) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(lbl, style = MaterialTheme.typography.labelLarge, color = if (selected) p.ink else p.muted)
                                }
                            }
                        }
                    }
                }
            }

            if (st.partner != null) {
                item(key = "actions_bar") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { vm.openDialog(PupDialog.GiveConsequence) },
                            enabled = canGiveCons.ok && hasActiveCons,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("give_consequence_button")
                        ) {
                            Icon(Icons.Rounded.Gavel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Consequence")
                        }
                        OutlinedButton(
                            onClick = { vm.openDialog(PupDialog.DeductPoints) },
                            enabled = canDeduct.ok && hasActiveDeduct,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("deduct_points_button")
                        ) {
                            Icon(Icons.Rounded.RemoveCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Deduct pts")
                        }
                    }
                }
            }

            if (pendingForMe.isNotEmpty()) {
                item(key = "cons_pending_h") { SectionHeader("Open consequences for you") }
                item(key = "cons_pending_list") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            pendingForMe.forEachIndexed { idx, q ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                    Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(p.gold))
                                    Column(modifier = Modifier.weight(1f).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(q.title, style = MaterialTheme.typography.titleSmall, color = p.ink)
                                        if (q.reason.isNotEmpty()) Text(q.reason, style = MaterialTheme.typography.bodySmall, color = p.muted)
                                        if (q.points > 0) Text("−${q.points} pts", style = PupType.monoSmall, color = p.gold)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (q.status == "pending") {
                                                Button(
                                                    onClick = { vm.respondConsequence(q.id, "accept") },
                                                    shape = MaterialTheme.shapes.small,
                                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                                ) { Text("Accept") }
                                            } else {
                                                Button(
                                                    onClick = { vm.respondConsequence(q.id, "done") },
                                                    shape = MaterialTheme.shapes.small,
                                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                                ) { Text("Mark done") }
                                            }
                                            OutlinedButton(
                                                onClick = { vm.respondConsequence(q.id, "decline") },
                                                shape = MaterialTheme.shapes.small,
                                                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                            ) { Text("Need to pause") }
                                        }
                                    }
                                }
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
                    EmptyCard(
                        icon = Icons.Rounded.Description,
                        title = "No agreements yet",
                        subtitle = "Document shared rules, limits, aftercare notes, or missed-task allowances."
                    )
                }
            } else {
                item(key = "agreements_ledger") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            liveAgreements.forEachIndexed { idx, ag ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                val status = PupCoreFeatures.agreementStatus(st, ag, now)
                                val isShared = ag.kind in PupConstants.SHARED_KINDS
                                val myConsent = ag.consents[st.deviceId]
                                val iAgreed = myConsent?.v == ag.updatedAt && myConsent.yes
                                val canEdit = PupCoreFeatures.canEditAgreement(ag, st.deviceId)
                                val stripeColor = when {
                                    status.active -> p.mint
                                    status.withdrawn.isNotEmpty() -> p.danger
                                    else -> p.gold
                                }

                                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                    Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(stripeColor))
                                    Column(
                                        modifier = Modifier.weight(1f).padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = kindLabel(ag.kind),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = p.muted
                                            )
                                            Text(
                                                text = when {
                                                    !isShared -> if (status.agreed.size >= PupCore.consentMembers(st).size) "Acknowledged" else "Personal boundary"
                                                    status.active -> "Both agreed"
                                                    status.withdrawn.isNotEmpty() -> "Withdrawn"
                                                    else -> "Waiting on partner"
                                                },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = stripeColor
                                            )
                                        }
                                        Text(ag.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
                                        if (ag.details.isNotEmpty()) {
                                            Text(ag.details, style = MaterialTheme.typography.bodySmall, color = p.muted)
                                        }
                                        if (ag.points > 0) {
                                            Text("Cap: ${ag.points} pts", style = PupType.monoSmall, color = p.gold)
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            if (!iAgreed) {
                                                Button(
                                                    onClick = { vm.respondAgreement(ag.id, true) },
                                                    shape = MaterialTheme.shapes.small,
                                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(if (isShared) "Agree" else "Acknowledge")
                                                }
                                            } else {
                                                OutlinedButton(
                                                    onClick = { vm.respondAgreement(ag.id, false) },
                                                    shape = MaterialTheme.shapes.small,
                                                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                                                ) {
                                                    Text("Withdraw")
                                                }
                                            }
                                            Spacer(Modifier.weight(1f))
                                            if (canEdit) {
                                                IconButton(onClick = { vm.openDialog(PupDialog.AgreementEditor(ag)) }, modifier = Modifier.size(40.dp)) {
                                                    Icon(Icons.Rounded.Edit, contentDescription = "Edit agreement", tint = p.muted, modifier = Modifier.size(18.dp))
                                                }
                                                IconButton(onClick = { vm.deleteAgreement(ag.id) }, modifier = Modifier.size(40.dp)) {
                                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete agreement", tint = p.danger, modifier = Modifier.size(18.dp))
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

            if (recentCons.isNotEmpty()) {
                item(key = "cons_history_h") { SectionHeader("Consequence history") }
                item(key = "cons_history_table") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            recentCons.forEachIndexed { idx, q ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${q.title} · ${q.status}", style = MaterialTheme.typography.titleSmall, color = p.ink)
                                        if (q.reason.isNotEmpty()) Text(q.reason, style = MaterialTheme.typography.bodySmall, color = p.muted)
                                    }
                                    if (q.by == st.deviceId && (q.status == "pending" || q.status == "accepted")) {
                                        TextButton(onClick = { vm.respondConsequence(q.id, "cancel") }) { Text("Cancel") }
                                    } else if (q.by == st.deviceId) {
                                        IconButton(onClick = { vm.deleteConsequence(q.id) }, modifier = Modifier.size(40.dp)) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = p.danger, modifier = Modifier.size(18.dp))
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
}

private fun kindLabel(kind: String): String = when (kind) {
    "rule" -> "Rule"
    "consequence" -> "Consequence"
    "deduction" -> "Deduction"
    "selfclick" -> "Self-click"
    "missed" -> "Missed task"
    "limit" -> "Hard limit"
    "soft-limit" -> "Soft limit"
    "aftercare" -> "Aftercare"
    else -> kind.replaceFirstChar { it.uppercase() }
}
