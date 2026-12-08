package com.puptracker.app.core

import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

data class CheckinResult(
    val ok: Boolean,
    val checkin: Checkin? = null,
    val paused: Boolean = false,
    val setAside: Int = 0,
    val errors: List<FieldError> = emptyList()
)

data class SelfClickCheck(
    val ok: Boolean,
    val cost: Int = 0,
    val reason: String = "",
    val agreement: Agreement? = null
)

data class ConsequenceCheck(val ok: Boolean, val reason: String = "")

data class StageMarkResult(
    val ok: Boolean,
    val stage: GoalStage? = null,
    val points: Int = 0,
    val finished: Boolean = false,
    val goal: TrainingGoal? = null,
    val reason: String = ""
)

data class RedeemResult(val ok: Boolean, val reason: String = "", val needed: Int = 0)

object PupCoreFeatures {

    // ---- Rewards ----

    fun saveReward(
        state: PupState,
        id: String?,
        title: String,
        cost: Any?,
        emoji: String,
        description: String,
        ctx: PupContext
    ): OpResult<PupReward> {
        if (!PupCore.canManage(state, ctx.by)) return OpResult(false, errors = PupCore.NOT_OWNER)
        val v = Validation.validateRewardInput(title, cost, emoji, description)
        if (!v.ok || v.value == null) return OpResult(false, errors = v.errors)
        val valRes = v.value
        var reward = id?.let { rid -> state.rewards.find { it.id == rid && !it.deleted } }
        if (id != null && reward == null) {
            return OpResult(false, errors = listOf(FieldError("id", "Reward not found.")))
        }
        if (reward == null) {
            if (state.rewards.count { !it.deleted } >= PupLimits.REWARDS) {
                return OpResult(false, errors = listOf(FieldError("title", "Too many rewards.")))
            }
            reward = PupReward(id = CoreHelpers.newId("r"), title = valRes.title, deleted = false)
            state.rewards.add(reward)
        }
        reward.title = valRes.title
        reward.cost = valRes.cost
        reward.emoji = valRes.emoji
        reward.description = valRes.description
        reward.updatedAt = ctx.now
        reward.updatedBy = ctx.by
        LedgerProgress.addActivity(
            state,
            ctx.now,
            ctx.by,
            if (id != null) "reward-edited" else "reward-added",
            reward.id,
            reward.title
        )
        return OpResult(true, value = reward)
    }

    fun deleteReward(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        if (!PupCore.canManage(state, ctx.by)) return OpResult(false)
        val r = state.rewards.find { it.id == id && !it.deleted } ?: return OpResult(false)
        r.deleted = true
        r.updatedAt = ctx.now
        r.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "reward-deleted", id, r.title)
        return OpResult(true)
    }

    fun redeemReward(state: PupState, id: String, ctx: PupContext): RedeemResult {
        val r = state.rewards.find { it.id == id && !it.deleted } ?: return RedeemResult(false, reason = "missing")
        if (PupCore.roles(state).mode == "owner-pup") return RedeemResult(false, reason = "request")
        val balance = LedgerProgress.foldLedger(state.ledger, ctx.by).balance
        if (balance < r.cost) return RedeemResult(false, reason = "insufficient", needed = r.cost - balance)
        state.ledger.add(
            LedgerEntry(
                id = CoreHelpers.newId("l"),
                type = "redeem",
                rewardId = id,
                title = r.title,
                points = -r.cost,
                at = ctx.now,
                by = ctx.by,
                `for` = ctx.by
            )
        )
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "reward-redeemed", id, r.title)
        return RedeemResult(true)
    }

    // ---- Check-ins ----

    fun addCheckin(
        state: PupState,
        color: String,
        mood: Int,
        needs: List<String>,
        note: String,
        isPrivate: Boolean,
        ctx: PupContext
    ): CheckinResult {
        val v = Validation.validateCheckinInput(color, mood, needs, needsPresent = true, noteRaw = note, privateRaw = isPrivate)
        if (!v.ok || v.value == null) return CheckinResult(false, errors = v.errors)
        val valRes = v.value
        val c = Checkin(
            id = CoreHelpers.newId("c"),
            at = ctx.now,
            by = ctx.by,
            color = valRes.color,
            mood = valRes.mood,
            needs = valRes.needs.toMutableList(),
            note = valRes.note,
            `private` = valRes.`private`,
            updatedAt = ctx.now,
            updatedBy = ctx.by,
            deleted = false
        )
        state.checkins.add(c)
        state.checkins = Validation.trimNewest(state.checkins, PupLimits.CHECKINS, { it.at }, { it.id })
        if (!c.`private`) {
            LedgerProgress.addActivity(state, ctx.now, ctx.by, "checkin", c.id, c.color)
        }
        var paused = false
        if (c.color == "red" && !state.settings.paused) {
            state.settings.paused = true
            state.settings.pausedAt = ctx.now
            paused = true
            PupCore.touchMember(state, ctx.now)
            LedgerProgress.addActivity(state, ctx.now, ctx.by, "paused", c.id, "")
        }
        var setAside = 0
        if (c.color == "red") {
            for (q in state.consequences) {
                if (!q.deleted && q.to == ctx.by && (q.status == "pending" || q.status == "accepted")) {
                    closeConsequence(state, q, "declined", ctx)
                    setAside++
                }
            }
        }
        return CheckinResult(true, checkin = c, paused = paused, setAside = setAside)
    }

    fun deleteCheckin(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val c = state.checkins.find { it.id == id && !it.deleted }
        if (c == null || c.by != ctx.by) return OpResult(false)
        c.deleted = true
        c.note = ""
        c.needs.clear()
        c.mood = 0
        c.updatedAt = max(ctx.now, c.updatedAt + 1)
        c.updatedBy = ctx.by
        return OpResult(true)
    }

    fun hasCheckinOn(state: PupState, by: String, key: String): Boolean =
        state.checkins.any { !it.deleted && it.by == by && DateRecurrence.dateKey(it.at) == key }

    fun latestCheckin(state: PupState, by: String): Checkin? {
        var best: Checkin? = null
        for (c in state.checkins) {
            if (!c.deleted && c.by == by && (best == null || c.at > best.at || (c.at == best.at && c.id > best.id))) {
                best = c
            }
        }
        return best
    }

    fun checkinHistory(state: PupState, by: String, now: Long, days: Int): List<CheckinDayDot> {
        val rank = mapOf("green" to 1, "yellow" to 2, "red" to 3)
        val todayC = DateRecurrence.parseDateKey(DateRecurrence.dateKey(now)) ?: return emptyList()
        val out = MutableList(days) { i ->
            val c = DateRecurrence.addDays(todayC, -(days - 1 - i))
            CheckinDayDot(DateRecurrence.civilKey(c), DateRecurrence.dayNumber(c), null, 0)
        }
        val idxMap = out.withIndex().associate { it.value.key to it.index }
        for (c in state.checkins) {
            if (c.deleted || c.by != by) continue
            val i = idxMap[DateRecurrence.dateKey(c.at)] ?: continue
            val cur = out[i]
            val curRank = cur.color?.let { rank[it] ?: 0 } ?: 0
            val newRank = rank[c.color] ?: 0
            out[i] = cur.copy(
                count = cur.count + 1,
                color = if (cur.color == null || newRank > curRank) c.color else cur.color
            )
        }
        return out
    }

    fun partnerAlert(state: PupState, now: Long): Checkin? {
        val partner = state.partner ?: return null
        val c = latestCheckin(state, partner.deviceId) ?: return null
        return if (c.color != "green" && now - c.at < PupConstants.DAY_MS) c else null
    }

    // ---- Notes & Clicker ----

    fun canClick(state: PupState): String {
        val partner = state.partner ?: return "Pair with your partner first."
        val r = PupCore.roles(state)
        if (r.mode == "owner-pup" && r.owner != state.deviceId) {
            return "Clicks go from the owner to the pup. You can click yourself instead."
        }
        val pm = state.members[partner.deviceId]
        if (pm != null && pm.paused) {
            return "${pm.name.ifEmpty { "Your partner" }} is taking a break, so clicks are off until they resume."
        }
        return ""
    }

    fun selfClickAgreement(state: PupState, now: Long): Agreement? =
        state.agreements
            .filter { !it.deleted && it.kind == "selfclick" && agreementStatus(state, it, now).active }
            .maxByOrNull { it.updatedAt }

    fun canSelfClick(state: PupState, now: Long): SelfClickCheck {
        val r = PupCore.roles(state)
        if (r.mode == "owner-pup" && r.owner == state.deviceId) {
            return SelfClickCheck(false, reason = "Owners click their pup instead.")
        }
        val a = selfClickAgreement(state, now)
        if (a == null && r.mode == "owner-pup") {
            return SelfClickCheck(false, reason = "Agree a self-click price with your owner in Agreements first.")
        }
        val cost = a?.points ?: 0
        val bal = LedgerProgress.foldLedger(state.ledger, PupCore.earnerFor(state, state.deviceId)).balance
        if (cost > bal) {
            return SelfClickCheck(false, cost = cost, reason = "A self-click costs $cost pts. You need ${cost - bal} more.")
        }
        return SelfClickCheck(true, cost = cost, agreement = a)
    }

    fun selfClick(state: PupState, ctx: PupContext): OpResult<Int> {
        val can = canSelfClick(state, ctx.now)
        if (!can.ok) return OpResult(false, errors = listOf(FieldError("_", can.reason)))
        if (can.cost > 0) {
            val who = PupCore.earnerFor(state, ctx.by)
            val e = LedgerEntry(
                id = CoreHelpers.newId("l-sc"),
                type = "adjust",
                title = "🔔 Self-click",
                points = -can.cost,
                at = ctx.now,
                by = ctx.by,
                `for` = who
            )
            state.ledger.add(e)
            LedgerProgress.addActivity(state, ctx.now, ctx.by, "self-click", e.id, "${can.cost} pts")
        }
        return OpResult(true, value = can.cost, points = can.cost)
    }

    fun sendNote(
        state: PupState,
        textRaw: String?,
        emojiRaw: String?,
        pointsRaw: Any?,
        clicksRaw: Any?,
        ctx: PupContext
    ): OpResult<KindNote> {
        val errors = mutableListOf<FieldError>()
        val text = CoreHelpers.cleanText(textRaw, PupLimits.NOTE_TEXT)
        val clicks = if (clicksRaw == null || clicksRaw == "") 0 else Validation.strictInt(clicksRaw)
        if (clicks == null || clicks < 0 || clicks > PupLimits.CLICKS) {
            errors.add(FieldError("clicks", "Send 1–${PupLimits.CLICKS} clicks at a time."))
        }
        val validClicks = clicks ?: 0
        if (text.isEmpty() && validClicks == 0) {
            errors.add(FieldError("text", "Write a few kind words."))
        }
        if (validClicks > 0) {
            val why = canClick(state)
            if (why.isNotEmpty()) errors.add(FieldError("_", why))
        }
        val points = if (pointsRaw == null || pointsRaw == "") 0 else Validation.strictInt(pointsRaw)
        if (points == null || points < 0 || points > PupLimits.PRAISE_MAX) {
            errors.add(FieldError("points", "Bonus points must be 0–${PupLimits.PRAISE_MAX}."))
        }
        val validPoints = points ?: 0
        val r = PupCore.roles(state)
        if (validPoints > 0 && r.mode == "owner-pup" && r.owner != ctx.by) {
            errors.add(FieldError("points", "Only the pup earns points, so only the owner can add bonus points."))
        }
        if (errors.isNotEmpty()) return OpResult(false, errors = errors)
        val note = KindNote(
            id = CoreHelpers.newId("n"),
            at = ctx.now,
            by = ctx.by,
            to = state.partner?.deviceId ?: "",
            text = text,
            emoji = emojiRaw?.takeIf { it in PupConstants.NOTE_EMOJI } ?: PupConstants.NOTE_EMOJI[0],
            points = validPoints,
            clicks = validClicks,
            updatedAt = ctx.now,
            updatedBy = ctx.by,
            deleted = false
        )
        state.notes.add(note)
        state.notes = Validation.trimNewest(state.notes, PupLimits.NOTES, { it.at }, { it.id })
        if (validPoints > 0) {
            state.ledger.add(
                LedgerEntry(
                    id = "l-${note.id}",
                    type = "adjust",
                    title = CoreHelpers.cleanText("${note.emoji} ${text.ifEmpty { "Click!" }}", 140),
                    points = validPoints,
                    at = ctx.now,
                    by = ctx.by,
                    `for` = note.to.ifEmpty { ctx.by }
                )
            )
        }
        val actText = if (validClicks > 0) {
            if (validClicks > 1) "×$validClicks${if (text.isNotEmpty()) " $text" else ""}" else text
        } else text
        LedgerProgress.addActivity(state, ctx.now, ctx.by, if (validClicks > 0) "clicked" else "praise", note.id, actText)
        return OpResult(true, value = note)
    }

    fun visibleNotes(state: PupState, now: Long): List<KindNote> {
        val from = LedgerProgress.activityCutoff(state.settings.notesKeep, now)
        val hidden = state.hiddenNotes.toHashSet()
        return state.notes.filter { !it.deleted && it.id !in hidden && it.at >= from }.sortedByDescending { it.at }
    }

    fun hideNote(state: PupState, id: String): OpResult<Unit> {
        if (state.notes.none { it.id == id }) return OpResult(false)
        val cap = PupLimits.NOTES * 2
        val updated = state.hiddenNotes.filter { it != id } + id
        state.hiddenNotes = (if (updated.size > cap) updated.takeLast(cap) else updated).toMutableList()
        state.notes.removeAll { it.id == id }
        return OpResult(true)
    }

    fun pruneNotes(state: PupState, now: Long): Int {
        val from = LedgerProgress.activityCutoff(state.settings.notesKeep, now)
        val hidden = state.hiddenNotes.toHashSet()
        val before = state.notes.size
        state.notes.removeAll { it.at < from || it.id in hidden }
        return before - state.notes.size
    }

    fun deleteNote(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val n = state.notes.find { it.id == id && !it.deleted } ?: return OpResult(false)
        if (n.by != ctx.by) return OpResult(false)
        n.deleted = true
        n.text = ""
        n.updatedAt = max(ctx.now, n.updatedAt + 1)
        n.updatedBy = ctx.by
        return OpResult(true)
    }

    // ---- Agreements & Reviews ----

    fun canEditAgreement(a: Agreement, by: String): Boolean =
        a.kind in PupConstants.SHARED_KINDS || a.createdBy == by

    fun setConsent(a: Agreement, by: String, yes: Boolean, now: Long) {
        val prev = a.consents[by]
        a.consents[by] = Consent(v = a.updatedAt, yes = yes, at = max(now, if (prev != null) prev.at + 1 else 0L))
    }

    fun saveAgreement(
        state: PupState,
        id: String?,
        kind: String?,
        title: String?,
        details: String?,
        reviewOn: String?,
        points: Any?,
        ctx: PupContext
    ): OpResult<Agreement> {
        val v = Validation.validateAgreementInput(kind, title, details, reviewOn, points)
        if (!v.ok || v.value == null) return OpResult(false, errors = v.errors)
        val valRes = v.value
        var a = id?.let { aid -> state.agreements.find { it.id == aid && !it.deleted } }
        if (id != null && a == null) return OpResult(false, errors = listOf(FieldError("title", "Agreement not found.")))
        if (a != null && !canEditAgreement(a, ctx.by)) {
            return OpResult(false, errors = listOf(FieldError("title", "Only the person who set this can change it.")))
        }
        if (a != null && a.kind != valRes.kind && a.createdBy != ctx.by) {
            return OpResult(false, errors = listOf(FieldError("kind", "Only the person who added this can change its kind.")))
        }
        if (a != null && a.kind == valRes.kind && a.title == valRes.title && a.details == valRes.details &&
            a.reviewOn == valRes.reviewOn && a.points == valRes.points
        ) {
            return OpResult(true, value = a, reason = "unchanged")
        }
        if (a == null) {
            if (state.agreements.count { !it.deleted } >= PupLimits.AGREEMENTS) {
                return OpResult(false, errors = listOf(FieldError("title", "Too many agreements.")))
            }
            a = Agreement(
                id = CoreHelpers.newId("g"),
                kind = valRes.kind,
                title = valRes.title,
                createdAt = ctx.now,
                createdBy = ctx.by,
                deleted = false
            )
            state.agreements.add(a)
        }
        a.kind = valRes.kind
        a.title = valRes.title
        a.details = valRes.details
        a.reviewOn = valRes.reviewOn
        a.points = valRes.points
        a.updatedAt = max(ctx.now, a.updatedAt + 1)
        a.updatedBy = ctx.by
        setConsent(a, ctx.by, true, ctx.now)
        LedgerProgress.addActivity(
            state,
            ctx.now,
            ctx.by,
            if (id != null) "agreement-edited" else "agreement-added",
            a.id,
            a.title
        )
        return OpResult(true, value = a)
    }

    fun respondAgreement(state: PupState, id: String, yes: Boolean, ctx: PupContext): OpResult<Unit> {
        val a = state.agreements.find { it.id == id && !it.deleted } ?: return OpResult(false)
        setConsent(a, ctx.by, yes, ctx.now)
        val type = when {
            !yes -> "agreement-withdrawn"
            a.kind in PupConstants.SHARED_KINDS -> "agreement-agreed"
            else -> "agreement-acknowledged"
        }
        LedgerProgress.addActivity(state, ctx.now, ctx.by, type, a.id, a.title)
        return OpResult(true)
    }

    fun deleteAgreement(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val a = state.agreements.find { it.id == id && !it.deleted } ?: return OpResult(false)
        if (!canEditAgreement(a, ctx.by)) return OpResult(false)
        a.deleted = true
        a.updatedAt = max(ctx.now, a.updatedAt + 1)
        a.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "agreement-deleted", a.id, a.title)
        return OpResult(true)
    }

    fun agreementStatus(state: PupState, a: Agreement, now: Long): AgreementStatus {
        val ids = PupCore.consentMembers(state)
        fun current(id: String) = a.consents[id]?.let { it.v == a.updatedAt } == true
        val agreed = ids.filter { current(it) && a.consents[it]?.yes == true }
        val withdrawn = ids.filter { current(it) && a.consents[it]?.yes == false }
        val waiting = ids.filter { !current(it) }
        return AgreementStatus(
            active = if (a.kind in PupConstants.SHARED_KINDS) agreed.size == ids.size else true,
            agreed = agreed,
            withdrawn = withdrawn,
            waiting = waiting,
            needsReview = a.reviewOn.isNotEmpty() && a.reviewOn <= DateRecurrence.dateKey(now)
        )
    }

    fun setReviewPlan(state: PupState, months: Int, ctx: PupContext): OpResult<Unit> {
        if (months !in PupConstants.REVIEW_MONTHS) return OpResult(false)
        val prev = state.reviewPlan
        state.reviewPlan = ReviewPlan(months, max(ctx.now, prev.updatedAt + 1), ctx.by)
        return OpResult(true)
    }

    fun lastReviewed(a: Agreement, who: String): Long {
        val c = a.consents[who]
        if (a.deleted || c == null || c.v != a.updatedAt || !c.yes) return 0L
        return max(c.at, a.reviews[who] ?: 0L)
    }

    fun reviewEvery(state: PupState): Long {
        val m = state.reviewPlan.months
        return if (m in PupConstants.REVIEW_MONTHS) m * PupConstants.MONTH_MS else 0L
    }

    fun agreementsToReview(state: PupState, who: String, now: Long): List<Agreement> {
        val every = reviewEvery(state)
        if (every <= 0L) return emptyList()
        return state.agreements
            .map { it to lastReviewed(it, who) }
            .filter { (_, last) -> last > 0L && last + every <= now }
            .sortedBy { it.second }
            .map { it.first }
    }

    fun nextReviewAt(state: PupState, who: String): Long {
        val every = reviewEvery(state)
        if (every <= 0L) return 0L
        val minLast = state.agreements.map { lastReviewed(it, who) }.filter { it > 0L }.minOrNull() ?: return 0L
        return minLast + every
    }

    fun keepAgreement(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val a = state.agreements.find { it.id == id && !it.deleted } ?: return OpResult(false)
        if (lastReviewed(a, ctx.by) == 0L) return OpResult(false)
        a.reviews[ctx.by] = max(ctx.now, (a.reviews[ctx.by] ?: 0L) + 1)
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "agreement-kept", a.id, a.title)
        return OpResult(true)
    }

    fun reviewReminder(state: PupState, now: Long): ReminderSpec? {
        if (!state.settings.notifications || state.settings.paused) return null
        val at = nextReviewAt(state, state.deviceId)
        if (at <= 0L || at <= now) return null
        return ReminderSpec(
            id = "review-${DateRecurrence.dateKey(at).replace("-", "")}",
            kind = "info",
            at = at,
            title = "Pup Tracker",
            text = "📜 Time to look over your agreements together"
        )
    }

    // ---- Training goals ----

    fun findGoal(state: PupState, id: String): TrainingGoal? = state.goals.find { it.id == id && !it.deleted }

    fun goalFinished(g: TrainingGoal?): Boolean = g != null && g.stages.isNotEmpty() && g.stages.all { it.doneAt > 0L }

    fun canMarkGoal(state: PupState, by: String): Boolean {
        val r = PupCore.roles(state)
        return r.mode != "owner-pup" || r.owner == by
    }

    fun saveGoal(
        state: PupState,
        id: String?,
        title: String,
        emoji: String,
        details: String,
        stages: List<Validation.GoalStageInput>,
        ctx: PupContext
    ): OpResult<TrainingGoal> {
        if (!PupCore.canManage(state, ctx.by)) return OpResult(false, errors = PupCore.NOT_OWNER)
        var g = id?.let { findGoal(state, it) }
        if (id != null && g == null) return OpResult(false, errors = listOf(FieldError("title", "Goal not found.")))
        val done = g?.stages?.filter { it.doneAt > 0L }.orEmpty()
        val doneIds = done.map { it.id }.toHashSet()
        val doneInputs = done.map { Validation.GoalStageInput(it.id, it.title, it.points, it.doneAt, it.doneBy, it.round) }
        val todoInputs = stages.filter { it.id == null || it.id !in doneIds }.map { s ->
            val old = g?.stages?.find { o -> o.id == s.id }
            Validation.GoalStageInput(s.id, s.title, s.points, 0L, "", old?.round ?: 0)
        }
        val v = Validation.validateGoalInput(title, emoji, details, doneInputs + todoInputs)
        if (!v.ok || v.value == null) return OpResult(false, errors = v.errors)
        val valRes = v.value
        if (g == null) {
            if (state.goals.count { !it.deleted } >= PupLimits.GOALS) {
                return OpResult(false, errors = listOf(FieldError("title", "Too many goals.")))
            }
            g = TrainingGoal(
                id = CoreHelpers.newId("gl"),
                title = valRes.title,
                createdAt = ctx.now,
                createdBy = ctx.by,
                deleted = false
            )
            state.goals.add(g)
        }
        g.title = valRes.title
        g.emoji = valRes.emoji
        g.details = valRes.details
        g.stages = valRes.stages
        g.updatedAt = max(ctx.now, g.updatedAt + 1)
        g.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, if (id != null) "goal-edited" else "goal-added", g.id, g.title)
        return OpResult(true, value = g)
    }

    fun deleteGoal(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        if (!PupCore.canManage(state, ctx.by)) return OpResult(false)
        val g = findGoal(state, id) ?: return OpResult(false)
        g.deleted = true
        g.updatedAt = max(ctx.now, g.updatedAt + 1)
        g.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "goal-deleted", id, g.title)
        return OpResult(true)
    }

    fun stageKey(g: TrainingGoal, s: GoalStage): String = "${g.id.drop(3)}-${s.id}-${s.round}"

    fun markStage(state: PupState, goalId: String, ctx: PupContext): StageMarkResult {
        val g = findGoal(state, goalId) ?: return StageMarkResult(false, reason = "That goal is gone.")
        if (!canMarkGoal(state, ctx.by)) return StageMarkResult(false, reason = "Your owner marks stages done.")
        val stage = g.stages.firstOrNull { it.doneAt == 0L } ?: return StageMarkResult(false, reason = "Every stage is done already.")
        stage.doneAt = ctx.now
        stage.doneBy = ctx.by
        g.updatedAt = max(ctx.now, g.updatedAt + 1)
        g.updatedBy = ctx.by
        val who = PupCore.earnerFor(state, ctx.by)
        val id = "l-gs-${stageKey(g, stage)}"
        if (stage.points > 0 && state.ledger.none { it.id == id }) {
            state.ledger.add(
                LedgerEntry(
                    id = id,
                    type = "adjust",
                    title = CoreHelpers.cleanText("${g.emoji} ${stage.title}", 140),
                    points = stage.points,
                    at = ctx.now,
                    by = ctx.by,
                    `for` = who
                )
            )
        }
        val finished = goalFinished(g)
        LedgerProgress.addActivity(
            state,
            ctx.now,
            ctx.by,
            if (finished) "goal-finished" else "goal-stage",
            g.id,
            if (finished) g.title else "${g.title}: ${stage.title}"
        )
        return StageMarkResult(true, stage = stage, points = stage.points, finished = finished, goal = g)
    }

    fun undoStage(state: PupState, goalId: String, ctx: PupContext): OpResult<Unit> {
        val g = findGoal(state, goalId) ?: return OpResult(false)
        if (!canMarkGoal(state, ctx.by)) return OpResult(false)
        val stage = g.stages.lastOrNull { it.doneAt > 0L } ?: return OpResult(false)
        val key = stageKey(g, stage)
        val given = state.ledger.find { it.id == "l-gs-$key" }
        if (given != null) {
            state.ledger.add(
                LedgerEntry(
                    id = "l-gu-$key",
                    type = "adjust",
                    title = CoreHelpers.cleanText("Undone: ${stage.title}", 140),
                    points = -given.points,
                    at = max(ctx.now, given.at),
                    by = ctx.by,
                    `for` = LedgerProgress.forOf(given)
                )
            )
        }
        stage.doneAt = 0L
        stage.doneBy = ""
        stage.round++
        g.updatedAt = max(ctx.now, g.updatedAt + 1)
        g.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "goal-undone", g.id, "${g.title}: ${stage.title}")
        return OpResult(true)
    }

    // ---- Sealed letters ----

    fun findLetter(state: PupState, id: String): SealedLetter? = state.letters.find { it.id == id && !it.deleted }

    fun saveLetter(
        state: PupState,
        id: String?,
        title: String?,
        body: String?,
        opensAt: String?,
        goalId: String?,
        ctx: PupContext
    ): OpResult<SealedLetter> {
        val v = Validation.validateLetterInput(title, body, opensAt, goalId)
        if (!v.ok || v.value == null) return OpResult(false, errors = v.errors)
        val valRes = v.value
        if (valRes.goalId.isNotEmpty() && findGoal(state, valRes.goalId) == null) {
            return OpResult(false, errors = listOf(FieldError("goalId", "Choose a goal.")))
        }
        var l = id?.let { findLetter(state, it) }
        if (id != null && (l == null || l.by != ctx.by)) {
            return OpResult(false, errors = listOf(FieldError("body", "Only the writer can change a letter.")))
        }
        if (l != null && l.openedAt > 0L) {
            return OpResult(false, errors = listOf(FieldError("body", "It's been opened, so it can't be changed.")))
        }
        if (l == null) {
            if (state.letters.count { !it.deleted && it.by == ctx.by && it.openedAt == 0L } >= PupLimits.SEALED_LETTERS) {
                return OpResult(false, errors = listOf(FieldError("body", "That's a lot of sealed letters. Let some be opened first.")))
            }
            l = SealedLetter(
                id = CoreHelpers.newId("lt"),
                at = ctx.now,
                by = ctx.by,
                to = state.partner?.deviceId ?: ctx.by,
                openedAt = 0L,
                deleted = false
            )
            state.letters.add(l)
        }
        l.title = valRes.title
        l.body = valRes.body
        l.opensAt = valRes.opensAt
        l.goalId = valRes.goalId
        l.updatedAt = max(ctx.now, l.updatedAt + 1)
        l.updatedBy = ctx.by
        state.letters = Validation.trimNewest(state.letters, PupLimits.LETTERS, { it.at }, { it.id })
        LedgerProgress.addActivity(state, ctx.now, ctx.by, if (id != null) "letter-edited" else "letter-sealed", l.id, l.title)
        return OpResult(true, value = l)
    }

    fun letterReady(state: PupState, l: SealedLetter, now: Long): Boolean {
        if (l.opensAt.isNotEmpty()) {
            val ms = DateRecurrence.toMillis(l.opensAt) ?: return false
            return ms <= now
        }
        val g = state.goals.find { it.id == l.goalId }
        return g == null || g.deleted || goalFinished(g)
    }

    fun openLetter(state: PupState, id: String, ctx: PupContext): OpResult<SealedLetter> {
        val l = findLetter(state, id)
        if (l == null || l.to != ctx.by || l.openedAt > 0L) return OpResult(false)
        if (!letterReady(state, l, ctx.now)) return OpResult(false, reason = "Not yet: it's still sealed.")
        l.openedAt = ctx.now
        l.updatedAt = max(ctx.now, l.updatedAt + 1)
        l.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "letter-opened", l.id, l.title)
        return OpResult(true, value = l)
    }

    fun deleteLetter(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val l = findLetter(state, id)
        if (l == null || !(l.by == ctx.by || (l.to == ctx.by && l.openedAt > 0L))) return OpResult(false)
        l.deleted = true
        l.body = ""
        l.updatedAt = max(ctx.now, l.updatedAt + 1)
        l.updatedBy = ctx.by
        return OpResult(true)
    }

    fun letterReminders(state: PupState, now: Long, detailed: Boolean): List<ReminderSpec> {
        val out = mutableListOf<ReminderSpec>()
        for (l in state.letters) {
            if (l.deleted || l.to != state.deviceId || l.openedAt > 0L || l.opensAt.isEmpty()) continue
            val at = DateRecurrence.toMillis(l.opensAt) ?: continue
            if (at <= now) continue
            val from = if (l.by == state.deviceId) "you" else PupCore.memberNameOf(state, l.by)
            out.add(
                ReminderSpec(
                    id = "lt-${l.id.drop(3)}",
                    kind = "info",
                    at = at,
                    title = if (detailed) "💌 A sealed letter" else "Pup Tracker",
                    text = "A letter from $from can be opened now 💌"
                )
            )
        }
        return out
    }

    // ---- Consequences & Deductions & Requests ----

    fun partnerReadiness(state: PupState, now: Long): String {
        val partner = state.partner ?: return "Pair with your partner first."
        if (state.settings.paused) return "You're paused right now."
        val pm = state.members[partner.deviceId]
        if (pm != null && pm.paused) return "Your partner is paused. Check in with them instead."
        if (partnerAlert(state, now) != null) return "Your partner checked in yellow or red recently. Check in with them instead."
        return ""
    }

    fun canGiveConsequence(state: PupState, now: Long): ConsequenceCheck {
        val r = PupCore.roles(state)
        if (r.mode == "owner-pup" && r.owner != state.deviceId) {
            return ConsequenceCheck(false, "Only the owner gives consequences.")
        }
        val notReady = partnerReadiness(state, now)
        if (notReady.isNotEmpty()) return ConsequenceCheck(false, notReady)
        val to = state.partner!!.deviceId
        val open = state.consequences.count { !it.deleted && it.to == to && (it.status == "pending" || it.status == "accepted") }
        if (open >= PupLimits.OPEN_CONSEQUENCES) {
            return ConsequenceCheck(false, "There are already $open open consequences. Let one finish first.")
        }
        return ConsequenceCheck(true)
    }

    fun giveConsequence(state: PupState, agreementId: String, reasonRaw: String?, ctx: PupContext): OpResult<Consequence> {
        val a = state.agreements.find { it.id == agreementId && !it.deleted }
        if (a == null || a.kind != "consequence") {
            return OpResult(false, errors = listOf(FieldError("_", "Choose a consequence you both agreed to.")))
        }
        if (!agreementStatus(state, a, ctx.now).active) {
            return OpResult(false, errors = listOf(FieldError("_", "You both need to agree to this consequence first.")))
        }
        val can = canGiveConsequence(state, ctx.now)
        if (!can.ok) return OpResult(false, errors = listOf(FieldError("_", can.reason)))
        val reason = CoreHelpers.cleanText(reasonRaw, PupLimits.CONSEQUENCE_REASON)
        val q = Consequence(
            id = CoreHelpers.newId("q"),
            at = ctx.now,
            by = ctx.by,
            to = state.partner!!.deviceId,
            agreementId = a.id,
            title = a.title,
            details = a.details,
            points = a.points,
            reason = reason,
            status = "pending",
            updatedAt = ctx.now,
            updatedBy = ctx.by,
            deleted = false
        )
        state.consequences.add(q)
        state.consequences = Validation.trimNewest(state.consequences, PupLimits.CONSEQUENCES, { it.at }, { it.id })
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "consequence-given", q.id, q.title)
        return OpResult(true, value = q)
    }

    fun closeConsequence(state: PupState, q: Consequence, status: String, ctx: PupContext) {
        q.status = status
        q.updatedAt = max(ctx.now, q.updatedAt + 1)
        q.updatedBy = ctx.by
        LedgerProgress.reconcileConsequencePoints(state)
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "consequence-$status", q.id, q.title)
    }

    fun respondConsequence(state: PupState, id: String, action: String, ctx: PupContext): OpResult<Int> {
        val q = state.consequences.find { it.id == id && !it.deleted } ?: return OpResult(false)
        val open = q.status == "pending" || q.status == "accepted"
        if (action == "cancel") {
            if (q.by != ctx.by || !open) return OpResult(false)
            closeConsequence(state, q, "cancelled", ctx)
            return OpResult(true)
        }
        if (q.to != ctx.by) return OpResult(false)
        if (action == "decline" && open) {
            closeConsequence(state, q, "declined", ctx)
            return OpResult(true)
        }
        if (action == "done" && q.status == "accepted") {
            closeConsequence(state, q, "done", ctx)
            return OpResult(true)
        }
        if (action == "accept" && q.status == "pending") {
            q.status = "accepted"
            q.updatedAt = max(ctx.now, q.updatedAt + 1)
            q.updatedBy = ctx.by
            val bal = LedgerProgress.foldLedger(state.ledger, q.to).balance.coerceAtLeast(0)
            val cost = min(q.points, bal)
            if (cost > 0 && state.ledger.none { it.id == "l-q-${q.id}" }) {
                state.ledger.add(
                    LedgerEntry(
                        id = "l-q-${q.id}",
                        type = "adjust",
                        title = CoreHelpers.cleanText("⚖️ ${q.title}", 140),
                        points = -cost,
                        at = ctx.now,
                        by = ctx.by,
                        `for` = q.to
                    )
                )
            }
            LedgerProgress.addActivity(state, ctx.now, ctx.by, "consequence-accepted", q.id, q.title)
            return OpResult(true, value = cost, points = cost)
        }
        return OpResult(false)
    }

    fun deleteConsequence(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val q = state.consequences.find { it.id == id && !it.deleted } ?: return OpResult(false)
        if (q.by != ctx.by || q.status == "pending" || q.status == "accepted") return OpResult(false)
        q.deleted = true
        q.reason = ""
        q.details = ""
        q.updatedAt = max(ctx.now, q.updatedAt + 1)
        q.updatedBy = ctx.by
        return OpResult(true)
    }

    fun canDeduct(state: PupState, now: Long): ConsequenceCheck {
        val r = PupCore.roles(state)
        if (r.mode != "owner-pup" || r.owner != state.deviceId) {
            return ConsequenceCheck(false, "Only the owner can deduct points, once paired with the pup.")
        }
        val notReady = partnerReadiness(state, now)
        if (notReady.isNotEmpty()) return ConsequenceCheck(false, notReady)
        val recent = state.ledger.count {
            it.id.startsWith("l-d-") && LedgerProgress.forOf(it) == r.pup && now - it.at < PupConstants.DAY_MS
        }
        if (recent >= PupLimits.DEDUCTIONS_PER_DAY) {
            return ConsequenceCheck(false, "There have already been $recent deductions in the last 24 hours.")
        }
        return ConsequenceCheck(true)
    }

    fun deductPoints(
        state: PupState,
        agreementId: String,
        pointsRaw: Any?,
        reasonRaw: String?,
        ctx: PupContext
    ): OpResult<LedgerEntry> {
        val a = state.agreements.find { it.id == agreementId && !it.deleted }
        if (a == null || a.kind != "deduction") {
            return OpResult(false, errors = listOf(FieldError("_", "Choose a deduction allowance you both agreed to.")))
        }
        if (!agreementStatus(state, a, ctx.now).active) {
            return OpResult(false, errors = listOf(FieldError("_", "Your pup needs to agree to this allowance first.")))
        }
        val can = canDeduct(state, ctx.now)
        if (!can.ok) return OpResult(false, errors = listOf(FieldError("_", can.reason)))
        val pts = Validation.strictInt(pointsRaw)
        if (pts == null || pts < 1 || pts > a.points) {
            return OpResult(false, errors = listOf(FieldError("points", "Choose 1–${a.points} points.")))
        }
        val reason = CoreHelpers.cleanText(reasonRaw, PupLimits.CONSEQUENCE_REASON)
        if (reason.isEmpty()) return OpResult(false, errors = listOf(FieldError("reason", "Say briefly why.")))
        val pup = PupCore.roles(state).pup!!
        val bal = LedgerProgress.foldLedger(state.ledger, pup).balance.coerceAtLeast(0)
        val cost = min(pts, bal)
        if (cost <= 0) return OpResult(false, errors = listOf(FieldError("points", "Your pup has no points to take.")))
        val e = LedgerEntry(
            id = CoreHelpers.newId("l-d"),
            type = "adjust",
            title = CoreHelpers.cleanText("➖ $reason", 140),
            points = -cost,
            at = ctx.now,
            by = ctx.by,
            `for` = pup
        )
        state.ledger.add(e)
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "points-deducted", e.id, "$cost pts: $reason")
        return OpResult(true, value = e, points = cost)
    }

    fun requestLabel(q: PupRequest): String = when {
        q.kind == "reward" -> q.title
        q.text.isNotEmpty() -> q.text
        q.kind == "attention" -> "Some attention"
        else -> q.kind
    }

    fun sendRequest(
        state: PupState,
        kind: String?,
        rewardIdRaw: String?,
        textRaw: String?,
        ctx: PupContext
    ): OpResult<PupRequest> {
        fun no(field: String, msg: String) = OpResult<PupRequest>(false, errors = listOf(FieldError(field, msg)))
        val partner = state.partner ?: return no("_", "Pair with your partner first.")
        val r = PupCore.roles(state)
        if (r.mode == "owner-pup" && r.owner == ctx.by) return no("_", "Requests go from the pup to the owner.")
        if (kind == null || kind !in PupConstants.REQUEST_KINDS) return no("kind", "Choose what you're asking for.")
        val text = CoreHelpers.cleanText(textRaw, PupLimits.REQUEST_TEXT)
        var rewardId = ""
        var title = ""
        var cost = 0
        if (kind == "reward") {
            val rw = state.rewards.find { it.id == rewardIdRaw && !it.deleted } ?: return no("rewardId", "Choose a reward.")
            val bal = LedgerProgress.foldLedger(state.ledger, PupCore.earnerFor(state, ctx.by)).balance
            if (bal < rw.cost) return no("rewardId", "You need ${rw.cost - bal} more points for that.")
            rewardId = rw.id
            title = rw.title
            cost = rw.cost
        } else if (kind != "attention" && text.isEmpty()) {
            return no("text", "Write what you're asking for.")
        }
        val open = state.requests.count { !it.deleted && it.by == ctx.by && it.status == "pending" }
        if (open >= PupLimits.OPEN_REQUESTS) {
            return no("_", "You already have plenty of requests waiting. Give your partner a moment.")
        }
        val q = PupRequest(
            id = CoreHelpers.newId("rq"),
            at = ctx.now,
            by = ctx.by,
            to = partner.deviceId,
            kind = kind,
            text = text,
            rewardId = rewardId,
            title = title,
            cost = cost,
            status = "pending",
            reply = "",
            updatedAt = ctx.now,
            updatedBy = ctx.by,
            deleted = false
        )
        state.requests.add(q)
        state.requests = Validation.trimNewest(state.requests, PupLimits.REQUESTS, { it.at }, { it.id })
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "request-sent", q.id, requestLabel(q))
        return OpResult(true, value = q)
    }

    fun answerRequest(
        state: PupState,
        id: String,
        approve: Boolean,
        replyRaw: String?,
        ctx: PupContext
    ): OpResult<PupRequest> {
        val q = state.requests.find { it.id == id && !it.deleted }
        if (q == null || q.to != ctx.by || q.status != "pending") {
            return OpResult(false, errors = listOf(FieldError("_", "This request has already been answered.")))
        }
        if (approve && q.kind == "reward") {
            val earner = PupCore.earnerFor(state, q.by)
            val bal = LedgerProgress.foldLedger(state.ledger, earner).balance
            if (bal < q.cost) {
                return OpResult(false, errors = listOf(FieldError("_", "Not enough points any more ($bal of ${q.cost}).")))
            }
            if (state.ledger.none { it.id == "l-rq-${q.id}" }) {
                state.ledger.add(
                    LedgerEntry(
                        id = "l-rq-${q.id}",
                        type = "redeem",
                        rewardId = q.rewardId.ifEmpty { null },
                        title = q.title,
                        points = -q.cost,
                        at = ctx.now,
                        by = ctx.by,
                        `for` = earner
                    )
                )
            }
        }
        q.status = if (approve) "approved" else "declined"
        q.reply = CoreHelpers.cleanText(replyRaw, PupLimits.REQUEST_TEXT)
        q.updatedAt = max(ctx.now, q.updatedAt + 1)
        q.updatedBy = ctx.by
        LedgerProgress.addActivity(
            state,
            ctx.now,
            ctx.by,
            if (approve) "request-approved" else "request-declined",
            q.id,
            requestLabel(q)
        )
        return OpResult(true, value = q)
    }

    fun withdrawRequest(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val q = state.requests.find { it.id == id && !it.deleted }
        if (q == null || q.by != ctx.by || q.status != "pending") return OpResult(false)
        q.status = "withdrawn"
        q.updatedAt = max(ctx.now, q.updatedAt + 1)
        q.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "request-withdrawn", q.id, requestLabel(q))
        LedgerProgress.reconcileConsequencePoints(state)
        return OpResult(true)
    }
}
