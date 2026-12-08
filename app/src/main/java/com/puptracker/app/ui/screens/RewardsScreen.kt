package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.puptracker.app.ui.pendingRequestsForMe
import com.puptracker.app.ui.theme.LocalPupPalette

@Composable
fun RewardsScreen(
    ui: PupUiState,
    vm: PupViewModel,
    modifier: Modifier = Modifier
) {
    val p = LocalPupPalette.current
    val st = ui.state
    val canManage = remember(st) { PupCore.canManage(st, st.deviceId) }
    val roles = remember(st) { PupCore.roles(st) }
    val balance = remember(st) { LedgerProgress.summary(st, System.currentTimeMillis()).balance }
    val rewards = remember(st) { st.rewards.filter { !it.deleted }.sortedBy { it.cost } }
    val incoming = remember(st) { pendingRequestsForMe(st) }
    val outgoing = remember(st) { st.requests.filter { !it.deleted && it.by == st.deviceId }.sortedByDescending { it.at }.take(10) }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            if (canManage) {
                ExtendedFloatingActionButton(
                    onClick = { vm.openDialog(PupDialog.RewardEditor(null)) },
                    containerColor = p.accent,
                    contentColor = p.accentInk,
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text("Add reward") },
                    modifier = Modifier.testTag("add_reward_fab")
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
            item(key = "balance_card") {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("REWARD POINTS", style = MaterialTheme.typography.labelSmall, color = p.accent)
                            Text("$balance pts available", style = MaterialTheme.typography.headlineMedium, color = p.gold)
                        }
                        if (st.partner != null && !(roles.mode == "owner-pup" && roles.owner == st.deviceId)) {
                            FilledTonalButton(
                                onClick = { vm.openDialog(PupDialog.RequestComposer(null)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("ask_partner_button")
                            ) {
                                Text("🙋 Ask partner")
                            }
                        }
                    }
                }
            }

            if (incoming.isNotEmpty()) {
                item(key = "incoming_header") {
                    SectionHeader("Waiting for you", "Requests from ${PupCore.memberNameOf(st, st.partner?.deviceId ?: "")}")
                }
                items(incoming, key = { "in-${it.id}" }) { req ->
                    IncomingRequestCard(
                        req = req,
                        senderName = PupCore.memberNameOf(st, req.by),
                        onApprove = { vm.answerRequest(req.id, approve = true) },
                        onDecline = { vm.answerRequest(req.id, approve = false) }
                    )
                }
            }

            item(key = "rewards_header") {
                SectionHeader(
                    title = "Rewards (${rewards.size})",
                    subtitle = if (roles.mode == "owner-pup" && roles.pup == st.deviceId) "Ask your partner to redeem a reward" else "Spend points earned from routines and tasks"
                )
            }

            if (rewards.isEmpty()) {
                item(key = "rewards_empty") {
                    EmptyCard("🎁", "No rewards yet", "Add treats, playtime, or special choices to spend points on.")
                }
            } else {
                items(rewards, key = { "rw-${it.id}" }) { reward ->
                    val isParticipant = roles.mode == "owner-pup" && roles.pup == st.deviceId
                    val isOwner = roles.mode == "owner-pup" && roles.owner == st.deviceId
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(reward.emoji, fontSize = 30.sp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(reward.title, style = MaterialTheme.typography.titleMedium, color = p.ink)
                                Text("${reward.cost} pts", style = MaterialTheme.typography.labelLarge, color = p.gold)
                                if (reward.description.isNotEmpty()) {
                                    Text(reward.description, style = MaterialTheme.typography.bodySmall, color = p.muted)
                                }
                            }
                            if (!isOwner) {
                                Button(
                                    onClick = { vm.redeemOrRequestReward(reward) },
                                    enabled = balance >= reward.cost,
                                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentInk),
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("redeem_${reward.id}")
                                ) {
                                    Text(if (isParticipant) "Ask" else "Redeem")
                                }
                            }
                            if (canManage) {
                                IconButton(onClick = { vm.openDialog(PupDialog.RewardEditor(reward)) }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Edit reward", tint = p.muted)
                                }
                                IconButton(onClick = { vm.deleteReward(reward.id) }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete reward", tint = p.danger)
                                }
                            }
                        }
                    }
                }
            }

            if (outgoing.isNotEmpty()) {
                item(key = "outgoing_header") {
                    SectionHeader("Your recent requests")
                }
                items(outgoing, key = { "out-${it.id}" }) { req ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = p.panelElevated,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(PupCoreFeatures.requestLabel(req), style = MaterialTheme.typography.titleSmall, color = p.ink)
                                Text("Status: ${req.status}${if (req.reply.isNotEmpty()) " • ${req.reply}" else ""}", style = MaterialTheme.typography.bodySmall, color = p.muted)
                            }
                            if (req.status == "pending") {
                                TextButton(onClick = { vm.withdrawRequest(req.id) }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                                    Text("Withdraw")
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
private fun IncomingRequestCard(
    req: PupRequest,
    senderName: String,
    onApprove: () -> Unit,
    onDecline: () -> Unit
) {
    val p = LocalPupPalette.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = p.accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, p.accent),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("🙋 $senderName asked (${req.kind})", style = MaterialTheme.typography.labelLarge, color = p.accent)
            Text(PupCoreFeatures.requestLabel(req), style = MaterialTheme.typography.titleMedium, color = p.ink)
            if (req.kind == "reward" && req.cost > 0) {
                Text("Costs ${req.cost} pts", style = MaterialTheme.typography.bodySmall, color = p.gold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onApprove, modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("approve_req_${req.id}")) {
                    Text("Approve")
                }
                OutlinedButton(onClick = onDecline, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
                    Text("Decline")
                }
            }
        }
    }
}
