package com.puptracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Handshake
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
import com.puptracker.app.ui.pendingRequestsForMe
import com.puptracker.app.ui.theme.LocalPupPalette
import com.puptracker.app.ui.theme.PupType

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
                FloatingActionButton(
                    onClick = { vm.openDialog(PupDialog.RewardEditor(null)) },
                    shape = RoundedCornerShape(12.dp),
                    containerColor = p.accent,
                    contentColor = p.accentInk,
                    modifier = Modifier.testTag("add_reward_fab")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add reward")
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
            item(key = "balance_card") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = p.panel,
                    border = BorderStroke(1.dp, p.line),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Available balance", style = MaterialTheme.typography.labelMedium, color = p.muted)
                            Text("$balance pts", style = PupType.monoLarge, color = p.gold)
                        }
                        if (st.partner != null && !(roles.mode == "owner-pup" && roles.owner == st.deviceId)) {
                            OutlinedButton(
                                onClick = { vm.openDialog(PupDialog.RequestComposer(null)) },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("ask_partner_button")
                            ) {
                                Icon(Icons.Rounded.Handshake, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Ask partner")
                            }
                        }
                    }
                }
            }

            if (incoming.isNotEmpty()) {
                item(key = "incoming_header") {
                    SectionHeader("Waiting for you", "Requests from ${PupCore.memberNameOf(st, st.partner?.deviceId ?: "")}")
                }
                item(key = "incoming_list") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            incoming.forEachIndexed { idx, req ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                IncomingRequestRow(
                                    req = req,
                                    senderName = PupCore.memberNameOf(st, req.by),
                                    onApprove = { vm.answerRequest(req.id, approve = true) },
                                    onDecline = { vm.answerRequest(req.id, approve = false) }
                                )
                            }
                        }
                    }
                }
            }

            item(key = "rewards_header") {
                SectionHeader(
                    title = "Catalog (${rewards.size})",
                    subtitle = if (roles.mode == "owner-pup" && roles.pup == st.deviceId) "Ask your partner to redeem a reward" else "Spend points earned from routines and tasks"
                )
            }

            if (rewards.isEmpty()) {
                item(key = "rewards_empty") {
                    EmptyCard(
                        icon = Icons.Rounded.CardGiftcard,
                        title = "No rewards yet",
                        subtitle = "Add treats, playtime, or special choices to spend points on."
                    )
                }
            } else {
                item(key = "rewards_table") {
                    val isParticipant = roles.mode == "owner-pup" && roles.pup == st.deviceId
                    val isOwner = roles.mode == "owner-pup" && roles.owner == st.deviceId
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            rewards.forEachIndexed { idx, reward ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .background(p.panelElevated, MaterialTheme.shapes.small),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(reward.emoji)
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(reward.title, style = MaterialTheme.typography.titleSmall, color = p.ink)
                                        Text("${reward.cost} pts", style = PupType.monoSmall, color = p.gold)
                                        if (reward.description.isNotEmpty()) {
                                            Text(reward.description, style = MaterialTheme.typography.bodySmall, color = p.muted)
                                        }
                                    }
                                    if (!isOwner) {
                                        Button(
                                            onClick = { vm.redeemOrRequestReward(reward) },
                                            enabled = balance >= reward.cost,
                                            shape = MaterialTheme.shapes.small,
                                            colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentInk),
                                            modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("redeem_${reward.id}")
                                        ) {
                                            Text(if (isParticipant) "Ask" else "Redeem")
                                        }
                                    }
                                    if (canManage) {
                                        IconButton(onClick = { vm.openDialog(PupDialog.RewardEditor(reward)) }, modifier = Modifier.size(40.dp)) {
                                            Icon(Icons.Rounded.Edit, contentDescription = "Edit reward", tint = p.muted, modifier = Modifier.size(18.dp))
                                        }
                                        IconButton(onClick = { vm.deleteReward(reward.id) }, modifier = Modifier.size(40.dp)) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete reward", tint = p.danger, modifier = Modifier.size(18.dp))
                                        }
                                    }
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
                item(key = "outgoing_table") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = p.panel,
                        border = BorderStroke(1.dp, p.line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            outgoing.forEachIndexed { idx, req ->
                                if (idx > 0) HorizontalDivider(color = p.line)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(PupCoreFeatures.requestLabel(req), style = MaterialTheme.typography.titleSmall, color = p.ink)
                                        Text(
                                            "Status: ${req.status}${if (req.reply.isNotEmpty()) " · ${req.reply}" else ""}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = p.muted
                                        )
                                    }
                                    if (req.status == "pending") {
                                        TextButton(onClick = { vm.withdrawRequest(req.id) }, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) {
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
    }
}

@Composable
private fun IncomingRequestRow(
    req: PupRequest,
    senderName: String,
    onApprove: () -> Unit,
    onDecline: () -> Unit
) {
    val p = LocalPupPalette.current
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(p.accent))
        Column(modifier = Modifier.weight(1f).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$senderName asked (${req.kind})", style = MaterialTheme.typography.labelMedium, color = p.accent)
            Text(PupCoreFeatures.requestLabel(req), style = MaterialTheme.typography.titleSmall, color = p.ink)
            if (req.kind == "reward" && req.cost > 0) {
                Text("${req.cost} pts", style = PupType.monoSmall, color = p.gold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onApprove,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp).testTag("approve_req_${req.id}")
                ) {
                    Text("Approve")
                }
                OutlinedButton(
                    onClick = onDecline,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                ) {
                    Text("Decline")
                }
            }
        }
    }
}
