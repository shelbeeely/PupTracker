package com.puptracker.app.core

import kotlin.math.abs

object LedgerProgress {

    fun forOf(e: LedgerEntry): String = e.`for`?.ifEmpty { null } ?: e.by

    fun sortLedger(ledger: List<LedgerEntry>): List<LedgerEntry> =
        ledger.sortedWith { a, b ->
            val cmp = a.at.compareTo(b.at)
            if (cmp != 0) cmp else a.id.compareTo(b.id)
        }

    fun foldLedger(ledger: List<LedgerEntry>, who: String? = null): FoldedLedger {
        val done = linkedMapOf<String, LedgerEntry>()
        val failed = linkedMapOf<String, LedgerEntry>()
        val handled = hashSetOf<String>()
        val sorted = sortLedger(ledger)
        val excused = sorted.asSequence().filter { it.type == "excuse" }.mapNotNull { it.taskId }.toHashSet()
        val effective = mutableListOf<LedgerEntry>()
        var earned = 0
        var spent = 0
        var adjusted = 0
        var redemptions = 0

        fun mine(e: LedgerEntry): Boolean = who == null || forOf(e) == who

        for (e in sorted) {
            when (e.type) {
                "complete" -> {
                    val tid = e.taskId ?: continue
                    if (done.containsKey(tid) || failed.containsKey(tid)) continue
                    done[tid] = e
                    if (mine(e)) {
                        earned += e.points
                        effective.add(e)
                    }
                }
                "reopen" -> {
                    val tid = e.taskId ?: continue
                    val c = done.remove(tid) ?: continue
                    if (mine(c)) {
                        earned -= c.points
                        val idx = effective.lastIndexOf(c)
                        if (idx >= 0) effective.removeAt(idx)
                    }
                }
                "redeem" -> {
                    if (mine(e)) {
                        spent += abs(e.points)
                        redemptions++
                    }
                }
                "adjust" -> {
                    if (mine(e)) adjusted += e.points
                }
                "miss" -> {
                    val tid = e.taskId ?: continue
                    handled.add(tid)
                    if (done.containsKey(tid) || failed.containsKey(tid) || tid in excused) continue
                    failed[tid] = e
                    if (mine(e)) adjusted += e.points
                }
                "excuse" -> {
                    e.taskId?.let { handled.add(it) }
                }
                "forgive" -> {
                    val tid = e.taskId ?: continue
                    val f = failed.remove(tid) ?: continue
                    if (mine(f)) adjusted -= f.points
                }
            }
        }
        return FoldedLedger(
            done = done,
            failed = failed,
            handled = handled,
            effective = effective,
            earned = earned + adjusted,
            spent = spent,
            balance = earned + adjusted - spent,
            redemptions = redemptions
        )
    }

    fun isDone(state: PupState, taskId: String, folded: FoldedLedger? = null): Boolean =
        (folded ?: foldLedger(state.ledger)).done.containsKey(taskId)

    fun activityCutoff(keepKey: String?, now: Long): Long {
        val keep = PupConstants.ACTIVITY_KEEP[keepKey] ?: Long.MAX_VALUE
        return when (keep) {
            Long.MAX_VALUE -> Long.MIN_VALUE
            0L -> Long.MAX_VALUE
            else -> now - keep
        }
    }

    fun recentActivity(state: PupState, now: Long): List<ActivityEntry> {
        val from = activityCutoff(state.settings.activityKeep, now)
        return state.activity.filter { it.at >= from }.sortedByDescending { it.at }
    }

    fun pruneActivity(state: PupState, now: Long): Int {
        val from = activityCutoff(state.settings.activityKeep, now)
        if (from == Long.MIN_VALUE) return 0
        val before = state.activity.size
        state.activity.removeAll { it.at < from && it.type != "paused" && it.type != "resumed" }
        return before - state.activity.size
    }

    fun addActivity(state: PupState, at: Long, by: String, type: String, ref: String = "", text: String = "") {
        state.activity.add(
            ActivityEntry(
                id = CoreHelpers.newId("a"),
                at = at,
                by = by,
                type = type,
                ref = ref,
                text = CoreHelpers.cleanText(text, 140)
            )
        )
        if (state.activity.size > PupLimits.ACTIVITY) {
            val drop = state.activity.size - PupLimits.ACTIVITY
            state.activity.subList(0, drop).clear()
        }
    }

    fun reconcileConsequencePoints(state: PupState) {
        val ids = state.ledger.map { it.id }.toHashSet()
        for (q in state.consequences) {
            val charge = state.ledger.find { it.id == "l-q-${q.id}" }
            if (charge != null && (q.status == "declined" || q.status == "cancelled") && !ids.contains("l-qr-${q.id}") && charge.points < 0) {
                state.ledger.add(
                    LedgerEntry(
                        id = "l-qr-${q.id}",
                        type = "adjust",
                        title = CoreHelpers.cleanText("↩️ ${q.title}", 140),
                        points = -charge.points,
                        at = maxOf(q.updatedAt, charge.at),
                        by = q.updatedBy,
                        `for` = forOf(charge)
                    )
                )
                ids.add("l-qr-${q.id}")
            }
        }
        for (q in state.requests) {
            val charge = state.ledger.find { it.id == "l-rq-${q.id}" }
            if (charge != null && q.status != "approved" && !ids.contains("l-rqr-${q.id}")) {
                state.ledger.add(
                    LedgerEntry(
                        id = "l-rqr-${q.id}",
                        type = "adjust",
                        title = CoreHelpers.cleanText("↩️ ${q.title}", 140),
                        points = abs(charge.points),
                        at = maxOf(q.updatedAt, charge.at),
                        by = q.updatedBy,
                        `for` = forOf(charge)
                    )
                )
                ids.add("l-rqr-${q.id}")
            }
        }
    }

    fun assignLedgerOwners(state: PupState) {
        val notes = state.notes.associateBy { "l-${it.id}" }
        val qs = state.consequences.associateBy { it.id }
        val regex = Regex("^l-qr?-(.+)$")
        for (e in state.ledger) {
            if (!e.`for`.isNullOrEmpty()) continue
            val n = notes[e.id]
            if (n != null && n.to.isNotEmpty()) {
                e.`for` = n.to
                continue
            }
            val m = regex.matchEntire(e.id)
            val q = m?.let { qs[it.groupValues[1]] }
            if (q != null) e.`for` = q.to
        }
    }

    fun missedAgreement(state: PupState, now: Long): Agreement? =
        state.agreements
            .filter { !it.deleted && it.kind == "missed" && PupCoreFeatures.agreementStatus(state, it, now).active }
            .maxByOrNull { it.updatedAt }

    fun agreedSince(state: PupState, a: Agreement): Long =
        PupCore.consentMembers(state).maxOfOrNull { id ->
            val c = a.consents[id]
            if (c != null && c.v == a.updatedAt && c.yes) c.at else 0L
        } ?: 0L

    fun missTarget(state: PupState, task: PupTask): String? {
        val r = PupCore.roles(state)
        return when (r.mode) {
            "owner-pup" -> task.assignee ?: r.pup
            "solo" -> state.deviceId
            else -> null
        }
    }

    fun missExcused(state: PupState, who: String, missAt: Long, now: Long): String {
        val paused = if (who == state.deviceId) state.settings.paused else state.members[who]?.paused == true
        if (paused) return "paused"
        val hard = state.checkins.any {
            !it.deleted && it.by == who && (it.color == "yellow" || it.color == "red") &&
                it.at > missAt - PupConstants.DAY_MS && it.at <= now
        }
        return if (hard) "checked in yellow or red" else ""
    }

    fun processMissed(state: PupState, ctx: PupContext): List<LedgerEntry> {
        PupCore.settleHandIns(state, ctx)
        val a = missedAgreement(state, ctx.now) ?: return emptyList()
        val since = agreedSince(state, a)
        val out = mutableListOf<LedgerEntry>()
        val due = state.tasks
            .filter { !it.deleted }
            .mapNotNull { t -> DateRecurrence.toMillis(t.due)?.let { t to it } }
            .filter { (_, d) -> d >= since && d + PupConstants.MISS_GRACE_MS <= ctx.now }
            .sortedBy { it.second }

        for ((t, dueMs) in due) {
            val folded = foldLedger(state.ledger)
            if (folded.done.containsKey(t.id) || folded.handled.contains(t.id) || PupCore.handedInOnTime(state, t)) continue
            val who = missTarget(state, t) ?: continue
            val at = dueMs + PupConstants.MISS_GRACE_MS
            val why = missExcused(state, who, at, ctx.now)
            if (why.isNotEmpty()) {
                state.ledger.add(
                    LedgerEntry(
                        id = "l-exc-${t.id}",
                        type = "excuse",
                        taskId = t.id,
                        title = CoreHelpers.cleanText("Excused ($why): ${t.title}", 140),
                        points = 0,
                        at = at,
                        by = ctx.by,
                        `for` = who,
                        due = t.due
                    )
                )
                continue
            }
            val bal = foldLedger(state.ledger, who).balance.coerceAtLeast(0)
            val cost = minOf(a.points, bal)
            val entry = LedgerEntry(
                id = "l-miss-${t.id}",
                type = "miss",
                taskId = t.id,
                title = CoreHelpers.cleanText("⏰ Missed: ${t.title}", 140),
                points = if (cost > 0) -cost else 0,
                at = at,
                by = ctx.by,
                `for` = who,
                due = t.due
            )
            state.ledger.add(entry)
            addActivity(state, at, who, "task-missed", t.id, if (cost > 0) "${t.title} (−$cost pts)" else t.title)
            PupCore.addNextOccurrence(state, t, ctx)
            out.add(entry)
        }
        return out
    }

    fun canForgive(state: PupState, by: String): Boolean {
        val r = PupCore.roles(state)
        return if (r.mode == "owner-pup") r.owner == by else r.mode == "solo"
    }

    data class ForgiveResult(val ok: Boolean, val points: Int = 0, val reason: String = "")

    fun forgiveMiss(state: PupState, taskId: String, ctx: PupContext): ForgiveResult {
        if (!canForgive(state, ctx.by)) return ForgiveResult(false, reason = "Only the owner can forgive a missed task.")
        val f = foldLedger(state.ledger).failed[taskId]
        val task = state.tasks.find { it.id == taskId }
        if (f == null || task == null) return ForgiveResult(false, reason = "That task isn't missed.")
        state.ledger.add(
            LedgerEntry(
                id = CoreHelpers.newId("l-fg"),
                type = "forgive",
                taskId = taskId,
                title = CoreHelpers.cleanText("Forgiven: ${task.title}", 140),
                points = if (f.points != 0) -f.points else 0,
                at = maxOf(ctx.now, f.at),
                by = ctx.by,
                `for` = forOf(f)
            )
        )
        addActivity(state, ctx.now, ctx.by, "task-forgiven", taskId, task.title)
        return ForgiveResult(true, -f.points)
    }

    fun dailyCounts(state: PupState, now: Long, days: Int, who: String? = null): List<DayCount> {
        val person = who ?: PupCore.pointsPerson(state)
        val effective = foldLedger(state.ledger, person).effective
        val todayCivil = DateRecurrence.parseDateKey(DateRecurrence.dateKey(now))!!
        val out = MutableList(days) { i ->
            val c = DateRecurrence.addDays(todayCivil, -(days - 1 - i))
            DayCount(DateRecurrence.civilKey(c), DateRecurrence.dayNumber(c), 0, 0)
        }
        val idxMap = out.withIndex().associate { it.value.key to it.index }
        for (e in effective) {
            val idx = idxMap[DateRecurrence.dateKey(e.at)] ?: continue
            val cur = out[idx]
            out[idx] = cur.copy(count = cur.count + 1, points = cur.points + e.points)
        }
        return out
    }

    fun streaks(state: PupState, now: Long, who: String? = null): StreakSummary {
        val person = who ?: PupCore.pointsPerson(state)
        val effective = foldLedger(state.ledger, person).effective
        val days = effective.map { DateRecurrence.dateKey(it.at) }.toHashSet()
        val sortedNums = days.mapNotNull { DateRecurrence.parseDateKey(it)?.let { c -> DateRecurrence.dayNumber(c) } }.sorted()
        var best = 0
        var run = 0
        var prev: Long? = null
        for (n in sortedNums) {
            run = if (prev != null && n == prev + 1L) run + 1 else 1
            best = maxOf(best, run)
            prev = n
        }
        var c = DateRecurrence.parseDateKey(DateRecurrence.dateKey(now))!!
        if (!days.contains(DateRecurrence.civilKey(c))) c = DateRecurrence.addDays(c, -1)
        var current = 0
        while (days.contains(DateRecurrence.civilKey(c))) {
            current++
            c = DateRecurrence.addDays(c, -1)
        }
        return StreakSummary(current, best)
    }

    fun summary(state: PupState, now: Long, who: String? = null): ProgressSummary {
        val person = who ?: PupCore.pointsPerson(state)
        val folded = foldLedger(state.ledger, person)
        val last14 = dailyCounts(state, now, 14, person)
        val thisWeek = last14.subList(7, 14)
        val lastWeek = last14.subList(0, 7)
        val todayKey = DateRecurrence.dateKey(now)
        val monthPrefix = todayKey.take(7)
        val monthEntries = folded.effective.filter { DateRecurrence.dateKey(it.at).startsWith(monthPrefix) }
        val open = PupCore.visibleTasks(state).open
        val dueToday = state.tasks.filter { !it.deleted && it.due.startsWith(todayKey) }
        return ProgressSummary(
            balance = folded.balance,
            earned = folded.earned,
            spent = folded.spent,
            completedTotal = folded.effective.size,
            open = open.size,
            today = TodayProgress(dueToday.size, dueToday.count { folded.done.containsKey(it.id) }),
            week = WindowProgress(thisWeek, thisWeek.sumOf { it.count }, thisWeek.sumOf { it.points }),
            lastWeek = WindowProgress(lastWeek, lastWeek.sumOf { it.count }, lastWeek.sumOf { it.points }),
            month = WindowProgress(count = monthEntries.size, points = monthEntries.sumOf { it.points }),
            streak = streaks(state, now, person),
            redemptions = folded.redemptions
        )
    }

    private data class BadgeDef(val id: String, val emoji: String, val name: String, val hint: String, val test: (ProgressSummary) -> Boolean)

    private val BADGE_DEFS = listOf(
        BadgeDef("first-paw", "🐾", "First paw", "Complete your first task") { it.completedTotal >= 1 },
        BadgeDef("good-pup", "🦴", "Good pup", "Complete 10 tasks") { it.completedTotal >= 10 },
        BadgeDef("best-in-show", "🏆", "Best in show", "Complete 50 tasks") { it.completedTotal >= 50 },
        BadgeDef("three-day", "🌱", "Three-day trot", "Complete something 3 days in a row") { it.streak.best >= 3 },
        BadgeDef("week-walk", "🌈", "Week-long walk", "Complete something 7 days in a row") { it.streak.best >= 7 },
        BadgeDef("treat-jar", "🍪", "Treat jar", "Earn 100 points") { it.earned >= 100 },
        BadgeDef("first-treat", "🎁", "Treat time", "Redeem your first reward") { it.redemptions >= 1 }
    )

    fun badges(state: PupState, now: Long, who: String? = null): List<BadgeItem> {
        val s = summary(state, now, who)
        val base = BADGE_DEFS.map { b -> BadgeItem(b.id, b.emoji, b.name, b.hint, b.test(s)) }
        val trophies = state.goals.filter { !it.deleted && PupCoreFeatures.goalFinished(it) }
            .map { g -> BadgeItem("goal-${g.id}", g.emoji, g.title, "Training goal reached", earned = true, goal = true) }
        return base + trophies
    }
}
