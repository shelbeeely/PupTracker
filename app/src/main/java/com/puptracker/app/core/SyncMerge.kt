package com.puptracker.app.core

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class InviteHints(val code: String, val name: String = "", val role: String = "")

data class QueuedNativeAction(val type: String, val taskId: String, val at: Long)

object SyncMerge {

    // ---- Quiet hours & reminders ----

    fun inQuiet(minutes: Int, start: Int, end: Int): Boolean {
        if (start == end) return false
        return if (start < end) minutes in start until end else minutes >= start || minutes < end
    }

    fun applyQuietHours(atMs: Long, dueMs: Long, settings: Settings, now: Long): Long? {
        if (!settings.quietEnabled) return atMs
        val qs = DateRecurrence.parseHHMM(settings.quietStart)
        val qe = DateRecurrence.parseHHMM(settings.quietEnd)
        if (qs == null || qe == null) return atMs
        val d = Calendar.getInstance().apply { timeInMillis = atMs }
        val mins = d.get(Calendar.HOUR_OF_DAY) * 60 + d.get(Calendar.MINUTE)
        if (!inQuiet(mins, qs, qe)) return atMs

        val end = Calendar.getInstance().apply {
            timeInMillis = atMs
            set(Calendar.HOUR_OF_DAY, qe / 60)
            set(Calendar.MINUTE, qe % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (end.timeInMillis <= atMs) end.add(Calendar.DAY_OF_MONTH, 1)
        if (end.timeInMillis <= dueMs) return end.timeInMillis

        val start = Calendar.getInstance().apply {
            timeInMillis = atMs
            set(Calendar.HOUR_OF_DAY, qs / 60)
            set(Calendar.MINUTE, qs % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (start.timeInMillis > atMs) start.add(Calendar.DAY_OF_MONTH, -1)
        val early = start.timeInMillis - 60_000L
        return if (early > now) early else null
    }

    fun checkinReminderId(key: String): String = "checkin-${key.replace("-", "")}"

    fun checkinReminder(state: PupState, now: Long): ReminderSpec? {
        val s = state.settings
        if (!s.checkinReminder || !s.notifications || s.paused) return null
        val t = DateRecurrence.parseHHMM(s.checkinTime) ?: return null
        val d = Calendar.getInstance().apply { timeInMillis = now }
        val whenCal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, t / 60)
            set(Calendar.MINUTE, t % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayKey = DateRecurrence.dateKey(now)
        if (whenCal.timeInMillis <= now || PupCoreFeatures.hasCheckinOn(state, state.deviceId, todayKey)) {
            whenCal.add(Calendar.DAY_OF_MONTH, 1)
        }
        return ReminderSpec(
            id = checkinReminderId(DateRecurrence.dateKey(whenCal.timeInMillis)),
            at = whenCal.timeInMillis,
            title = "Pup Tracker",
            text = "Time for a quick check-in 🐾"
        )
    }

    fun computeReminders(state: PupState, now: Long): List<ReminderSpec> {
        val s = state.settings
        if (!s.notifications || s.paused) return emptyList()
        val lead = CoreHelpers.clampInt(s.leadMinutes, 0, 10080, 0)
        val vis = PupCore.visibleTasks(state)
        val detailed = s.notificationPrivacy == "detailed"
        val r = PupCore.roles(state)
        val missed = LedgerProgress.missedAgreement(state, now)
        val since = missed?.let { LedgerProgress.agreedSince(state, it) } ?: Long.MAX_VALUE
        val out = mutableListOf<ReminderSpec>()

        fun addUnit(
            id: String,
            dueMs: Long?,
            proof: Boolean,
            who: String?,
            title: String,
            what: String = "",
            generic: String = "",
            count: Int = 0,
            handedIn: Boolean = false
        ) {
            if (dueMs == null || dueMs + PupConstants.MISS_GRACE_MS <= now) return
            val forOther = r.mode == "owner-pup" && who != state.deviceId
            val offsets = when {
                forOther -> listOf(0)
                s.countdown -> PupConstants.COUNTDOWN + if (lead > 60) listOf(lead) else emptyList()
                else -> listOf(lead)
            }
            val seen = hashSetOf<Long>()
            for (off in offsets) {
                var at = dueMs - off * 60_000L
                if (!s.countdown && !forOther && at <= now) at = dueMs
                if (at <= now) continue
                at = applyQuietHours(at, dueMs, s, now) ?: continue
                if (at <= now || !seen.add(at)) continue
                val minutesBefore = ((dueMs - at) / 60_000.0).roundToInt()
                val who2 = if (forOther && who != null) PupCore.memberNameOf(state, who) else ""
                val text = if (detailed) {
                    if (minutesBefore > 0) {
                        val leadStr = DateRecurrence.describeLead(minutesBefore)
                        if (what.isNotEmpty()) "$what, due $leadStr" else "Due $leadStr"
                    } else if (forOther && who != null) {
                        "Due now for ${PupCore.memberNameOf(state, who)}"
                    } else if (what.isNotEmpty()) {
                        "$what, due now"
                    } else {
                        "Due now"
                    }
                } else {
                    val whoPart = if (forOther) "$who2 has" else "You have"
                    val itemPart = generic.ifEmpty { "a task" }
                    val timePart = if (minutesBefore > 0) DateRecurrence.describeLead(minutesBefore) else "now"
                    "$whoPart $itemPart due $timePart 🐾"
                }
                out.add(
                    ReminderSpec(
                        id = if (off == 0 || !s.countdown) id else "${id}_$off",
                        task = id,
                        proof = proof,
                        at = at,
                        title = if (detailed) title else "Pup Tracker",
                        text = text
                    )
                )
            }
            if (missed != null && who != null && dueMs >= since &&
                LedgerProgress.missExcused(state, who, dueMs + PupConstants.MISS_GRACE_MS, now).isEmpty() && !handedIn
            ) {
                val pts = missed.points * (if (count > 0) count else 1)
                val ptsSuffix = if (pts > 0) " (−$pts pts)" else ""
                val text = if (forOther) {
                    "${PupCore.memberNameOf(state, who)} missed ${if (count > 0) "routine steps" else "a task"}$ptsSuffix."
                } else {
                    val colonPts = if (pts > 0) ": −$pts pts" else ""
                    "${if (count > 0) "Routine steps were" else "A task was"} missed$colonPts. ${if (count > 0) "They're" else "It's"} locked now."
                }
                out.add(
                    ReminderSpec(
                        id = "${id}_miss",
                        task = id,
                        kind = "missed",
                        at = dueMs + PupConstants.MISS_GRACE_MS,
                        title = if (detailed) "⏰ Missed: $title" else "Pup Tracker",
                        text = text
                    )
                )
            }
        }

        for (t in vis.open) {
            if (PupCore.pendingSubmission(state, t.id) != null) continue
            addUnit(
                id = t.id,
                dueMs = DateRecurrence.toMillis(t.due),
                proof = PupCore.needsProof(t),
                who = LedgerProgress.missTarget(state, t),
                title = t.title,
                handedIn = PupCore.handedInOnTime(state, t)
            )
        }
        for (rt in state.routines) {
            if (rt.deleted) continue
            val days = linkedMapOf<String, MutableList<PupTask>>()
            for (t in state.tasks) {
                if (t.deleted || t.routineId != rt.id || vis.folded.done.containsKey(t.id) ||
                    vis.folded.failed.containsKey(t.id) || PupCore.pendingSubmission(state, t.id) != null
                ) continue
                days.getOrPut(t.due.take(10)) { mutableListOf() }.add(t)
            }
            for ((key, list) in days) {
                val left = list.size
                val late = list.count { !PupCore.handedInOnTime(state, it) }
                addUnit(
                    id = "rt-${rt.id.drop(3)}-${key.replace("-", "")}",
                    dueMs = DateRecurrence.toMillis(list[0].due),
                    proof = true,
                    who = LedgerProgress.missTarget(state, list[0]),
                    title = "${rt.emoji} ${rt.title}",
                    what = "$left step${if (left == 1) "" else "s"} left",
                    generic = "a routine",
                    count = late,
                    handedIn = late == 0
                )
            }
        }
        out.addAll(PupCoreFeatures.letterReminders(state, now, detailed))
        PupCoreFeatures.reviewReminder(state, now)?.let { out.add(it) }
        out.sortBy { it.at }
        val checkin = checkinReminder(state, now)
        return if (checkin != null) {
            listOf(checkin) + out.take(PupLimits.REMINDERS - 1)
        } else {
            out.take(PupLimits.REMINDERS)
        }
    }

    fun activeNoticeIds(state: PupState): List<String> {
        val vis = PupCore.visibleTasks(state)
        val ids = vis.open.map { it.id }.toMutableList()
        val groups = linkedSetOf<String>()
        for (t in state.tasks) {
            if (t.deleted || t.routineId == null || vis.folded.done.containsKey(t.id) || vis.folded.failed.containsKey(t.id)) continue
            groups.add("rt-${t.routineId!!.drop(3)}-${t.due.take(10).replace("-", "")}")
        }
        ids.addAll(groups)
        for (l in state.letters) {
            if (!l.deleted && l.to == state.deviceId && l.openedAt == 0L) ids.add("lt-${l.id.drop(3)}")
        }
        val due = PupCoreFeatures.nextReviewAt(state, state.deviceId)
        if (due > 0L) ids.add("review-${DateRecurrence.dateKey(due).replace("-", "")}")
        return ids
    }

    fun alertsFor(state: PupState, toId: String, now: Long): List<PartnerAlertPayload> {
        if (toId.isEmpty()) return emptyList()
        val me = state.deviceId
        val name = CoreHelpers.cleanText(state.profile.name, PupLimits.NAME).ifEmpty { "Your partner" }
        val since = now - PupConstants.DAY_MS
        val out = mutableListOf<PartnerAlertPayload>()
        fun add(id: String, at: Long, kind: String, title: String, text: String?) {
            if (at >= since && at <= now + 60_000L) {
                out.add(
                    PartnerAlertPayload(
                        id = id,
                        at = at,
                        kind = kind,
                        title = CoreHelpers.cleanText(title, 80),
                        text = CoreHelpers.cleanText(text ?: "", PupLimits.ALERT_TEXT)
                    )
                )
            }
        }
        for (n in state.notes) {
            if (n.deleted || n.by != me || n.to != toId) continue
            val pts = if (n.points > 0) " (+${n.points} pts)" else ""
            if (n.clicks > 0) {
                add("n:${n.id}", n.at, "click", "🔔 $name clicked you${if (n.clicks > 1) " ×${n.clicks}" else ""}", n.text + pts)
            } else {
                add("n:${n.id}", n.at, "note", "${n.emoji} Note from $name", n.text + pts)
            }
        }
        for (q in state.requests) {
            if (q.deleted) continue
            if (q.by == me && q.to == toId && q.status == "pending") {
                add("rq:${q.id}", q.at, "request", "🙋 $name asks", PupCoreFeatures.requestLabel(q))
            }
            if (q.to == me && q.by == toId && q.updatedBy == me && (q.status == "approved" || q.status == "declined")) {
                add("ra:${q.id}:${q.status}", q.updatedAt, "answer", if (q.status == "approved") "✅ $name approved" else "$name declined", PupCoreFeatures.requestLabel(q))
            }
        }
        for (q in state.consequences) {
            if (q.deleted) continue
            if (q.by == me && q.to == toId && q.status == "pending") {
                add("q:${q.id}", q.at, "consequence", "⚖️ $name gave you a consequence", q.title)
            }
            if (q.to == me && q.by == toId && q.updatedBy == me && q.status in listOf("accepted", "declined", "done")) {
                add("qa:${q.id}:${q.status}", q.updatedAt, "answer", "⚖️ $name ${if (q.status == "done") "finished" else q.status}", q.title)
            }
        }
        for (e in state.ledger) {
            if (e.type == "miss" && e.by == me && now - e.at < PupConstants.DAY_MS) {
                val title = e.title.replace(Regex("^⏰ Missed:\\s*"), "")
                val pts = if (e.points != 0) " (−${abs(e.points)} pts)" else ""
                if (LedgerProgress.forOf(e) == toId) add("x:${e.id}", e.at, "missed", "⏰ A task was missed", title + pts)
                else if (LedgerProgress.forOf(e) == me) add("x:${e.id}", e.at, "missed", "⏰ $name missed a task", title + pts)
            }
            if (e.id.startsWith("l-d-") && e.by == me && LedgerProgress.forOf(e) == toId) {
                add("d:${e.id}", e.at, "deduction", "➖ $name took ${abs(e.points)} pts", e.title.replace(Regex("^➖\\s*"), ""))
            }
        }
        for (x in state.submissions) {
            if (x.deleted) continue
            if (x.by == me && x.status == "pending" && PupCore.proofReviewer(state, x.by) == toId) {
                add("pf:${x.id}", x.at, "proof", "📸 $name handed in a task", "${x.title} — tap to check it")
            }
            if (x.by == toId && x.reviewedBy == me && (x.status == "approved" || x.status == "returned")) {
                add(
                    "pa:${x.id}:${x.status}",
                    x.reviewedAt,
                    "proof-answer",
                    if (x.status == "approved") "✅ $name approved your proof" else "↩️ $name sent a task back",
                    x.title + if (x.reply.isNotEmpty()) ": ${x.reply}" else ""
                )
            }
        }
        for (c in state.checkins) {
            if (c.deleted || c.`private` || c.by != me || c.color == "green") continue
            add(
                "c:${c.id}",
                c.at,
                "checkin",
                if (c.color == "red") "🔴 $name called red" else "🟡 $name checked in yellow",
                if (c.color == "red") "Please check in gently." else ""
            )
        }
        for (t in state.tasks) {
            if (t.deleted || t.routineId != null || t.assignee != toId || t.updatedBy != me) continue
            if (state.tasks.any { o -> o.seriesId == t.seriesId && o.createdAt < t.createdAt }) continue
            add("t:${t.id}", t.createdAt, "task", "🐾 New task from $name", t.title)
        }
        val r = PupCore.roles(state)
        for (rt in state.routines) {
            if (!rt.deleted && rt.createdBy == me && r.mode == "owner-pup" && r.pup == toId) {
                add("rt:${rt.id}", rt.createdAt, "task", "${rt.emoji} New routine from $name", rt.title)
            }
        }
        for (e in state.ledger) {
            if (e.id.startsWith("l-rb-") && e.by == me && LedgerProgress.forOf(e) == toId) {
                add("rb:${e.id}", e.at, "note", "🔥 Streak bonus!", "${e.title.replace(Regex("^🔥\\s*"), "")} (+${e.points} pts)")
            }
        }
        for (g in state.goals) {
            if (g.deleted || r.mode != "owner-pup" || r.pup != toId) continue
            val lastStage = g.stages.lastOrNull()
            for (st in g.stages) {
                if (st.doneAt == 0L || st.doneBy != me) continue
                val last = st === lastStage
                add(
                    "gs:${g.id}:${st.id}:${st.round}",
                    st.doneAt,
                    "note",
                    if (last && PupCoreFeatures.goalFinished(g)) "🏆 Goal reached: ${g.title}" else "${g.emoji} $name marked a stage done",
                    "${st.title}${if (st.points > 0) " (+${st.points} pts)" else ""}"
                )
            }
        }
        for (l in state.letters) {
            if (l.deleted) continue
            if (l.by == me && l.to == toId && l.openedAt == 0L) {
                add(
                    "lt:${l.id}",
                    l.at,
                    "note",
                    "💌 $name sealed a letter for you",
                    if (l.title.isNotEmpty()) "“${l.title}”. It stays sealed until it's time." else "It stays sealed until it's time."
                )
            }
            if (l.to == me && l.by == toId && l.openedAt > 0L) {
                add("lo:${l.id}", l.openedAt, "note", "💌 $name opened your letter", l.title)
            }
        }
        for (a in state.agreements) {
            if (a.deleted || a.kind !in PupConstants.SHARED_KINDS || a.updatedBy != me) continue
            if (toId in PupCoreFeatures.agreementStatus(state, a, now).waiting) {
                add("ag:${a.id}:${a.updatedAt}", a.updatedAt, "agreement", "📜 $name proposed an agreement", a.title)
            }
        }
        return out.sortedByDescending { it.at }.take(PupLimits.ALERTS)
    }

    // ---- Merging & Applying Data ----

    private fun <T> newer(a: T, b: T, ts: (T) -> Long, by: (T) -> String): T {
        val ta = ts(a)
        val tb = ts(b)
        if (ta != tb) return if (ta > tb) a else b
        return if (by(a) >= by(b)) a else b
    }

    private fun <T> mergeById(a: List<T>, b: List<T>, idOf: (T) -> String, pick: (T, T) -> T): MutableList<T> {
        val map = linkedMapOf<String, T>()
        for (x in a) map[idOf(x)] = x
        for (x in b) {
            val id = idOf(x)
            val prev = map[id]
            map[id] = if (prev != null) pick(prev, x) else x
        }
        return map.values.toMutableList()
    }

    private fun mergeConsents(x: Map<String, Consent>, y: Map<String, Consent>): MutableMap<String, Consent> {
        val out = x.mapValues { it.value.deepCopy() }.toMutableMap()
        for ((id, c) in y) {
            val o = out[id]
            if (o == null || c.at > o.at || (c.at == o.at && (c.v > o.v || (c.v == o.v && o.yes && !c.yes)))) {
                out[id] = c.deepCopy()
            }
        }
        return out
    }

    private fun mergeReviews(x: Map<String, Long>, y: Map<String, Long>): MutableMap<String, Long> {
        val out = x.toMutableMap()
        for ((id, at) in y) {
            val cur = out[id]
            if (cur == null || at > cur) out[id] = at
        }
        return out
    }

    fun mergeAgreement(a: Agreement, b: Agreement): Agreement {
        val w = newer(a, b, { it.updatedAt }, { it.updatedBy })
        return w.copy(
            consents = mergeConsents(a.consents, b.consents),
            reviews = mergeReviews(a.reviews, b.reviews)
        )
    }

    fun mergeShared(local: PupState, remote: ValidatedData): ValidatedData {
        val tasks = mergeById(local.tasks, remote.tasks, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) }
            .sortedWith { x, y ->
                val cmp = x.createdAt.compareTo(y.createdAt)
                if (cmp != 0) cmp else x.id.compareTo(y.id)
            }.toMutableList()
        val bySlot = hashSetOf<String>()
        val liveSorted = tasks.withIndex().filter { !it.value.deleted }.sortedBy { it.value.id }
        for ((idx, t) in liveSorted) {
            val key = "${t.seriesId}|${t.due}"
            if (!bySlot.add(key)) {
                tasks[idx] = t.copy(deleted = true)
            }
        }
        val rewards = mergeById(local.rewards, remote.rewards, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) }
            .sortedWith { x, y ->
                val cmp = x.updatedAt.compareTo(y.updatedAt)
                if (cmp != 0) cmp else x.id.compareTo(y.id)
            }.toMutableList()
        val ledger = LedgerProgress.sortLedger(mergeById(local.ledger, remote.ledger, { it.id }) { a, _ -> a }).toMutableList()
        val activity = mergeById(local.activity, remote.activity, { it.id }) { a, _ -> a }
            .sortedWith { x, y ->
                val cmp = x.at.compareTo(y.at)
                if (cmp != 0) cmp else x.id.compareTo(y.id)
            }.let { list -> if (list.size > PupLimits.ACTIVITY) list.takeLast(PupLimits.ACTIVITY) else list }
            .toMutableList()

        val members = local.members.mapValues { it.value.deepCopy() }.toMutableMap()
        for ((id, m) in remote.members) {
            val cur = members[id]
            if (cur == null || m.updatedAt > cur.updatedAt) members[id] = m.deepCopy()
        }

        val checkins = Validation.trimNewest(
            mergeById(local.checkins, remote.checkins, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) },
            PupLimits.CHECKINS, { it.at }, { it.id }
        )
        val notes = Validation.trimNewest(
            mergeById(local.notes, remote.notes, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) },
            PupLimits.NOTES, { it.at }, { it.id }
        )
        val agreements = mergeById(local.agreements, remote.agreements, { it.id }, ::mergeAgreement)
            .sortedWith { x, y ->
                val cmp = x.createdAt.compareTo(y.createdAt)
                if (cmp != 0) cmp else x.id.compareTo(y.id)
            }.toMutableList()
        val consequences = Validation.trimNewest(
            mergeById(local.consequences, remote.consequences, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) },
            PupLimits.CONSEQUENCES, { it.at }, { it.id }
        )
        val requests = Validation.trimNewest(
            mergeById(local.requests, remote.requests, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) },
            PupLimits.REQUESTS, { it.at }, { it.id }
        )
        val submissions = Validation.trimNewest(
            mergeById(local.submissions, remote.submissions, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) },
            PupLimits.SUBMISSIONS, { it.at }, { it.id }
        )
        val routines = mergeById(local.routines, remote.routines, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) }
            .sortedWith { x, y ->
                val cmp = x.createdAt.compareTo(y.createdAt)
                if (cmp != 0) cmp else x.id.compareTo(y.id)
            }.toMutableList()
        val goals = mergeById(local.goals, remote.goals, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) }
            .sortedWith { x, y ->
                val cmp = x.createdAt.compareTo(y.createdAt)
                if (cmp != 0) cmp else x.id.compareTo(y.id)
            }.toMutableList()
        val letters = Validation.trimNewest(
            mergeById(local.letters, remote.letters, { it.id }) { a, b -> newer(a, b, { it.updatedAt }, { it.updatedBy }) },
            PupLimits.LETTERS, { it.at }, { it.id }
        )
        val reviewPlan = newer(local.reviewPlan, remote.reviewPlan, { it.updatedAt }, { it.updatedBy }).deepCopy()
        return ValidatedData(
            profile = local.profile.deepCopy(), settings = local.settings.deepCopy(),
            tasks = tasks, ledger = ledger, rewards = rewards, activity = activity, members = members,
            checkins = checkins, notes = notes, agreements = agreements, consequences = consequences,
            requests = requests, submissions = submissions, routines = routines, goals = goals,
            letters = letters, reviewPlan = reviewPlan
        )
    }

    fun applyMerge(state: PupState, merged: ValidatedData, now: Long): PupState {
        state.tasks = merged.tasks.map { it.deepCopy() }.toMutableList()
        state.rewards = merged.rewards.map { it.deepCopy() }.toMutableList()
        state.ledger = merged.ledger.map { it.deepCopy() }.toMutableList()
        state.activity = merged.activity.map { it.deepCopy() }.toMutableList()
        state.checkins = merged.checkins.map { it.deepCopy() }.toMutableList()
        state.notes = merged.notes.map { it.deepCopy() }.toMutableList()

        val mine = state.agreements.associateBy { it.id }
        state.agreements = merged.agreements.map { a ->
            val local = mine[a.id]
            var out = a.deepCopy()
            if (local != null && local.kind !in PupConstants.SHARED_KINDS && local.createdBy == state.deviceId) {
                out = local.deepCopy().also { copy ->
                    copy.consents = a.consents.mapValues { it.value.deepCopy() }.toMutableMap()
                    copy.reviews = a.reviews.toMutableMap()
                }
            }
            val localConsent = local?.consents?.get(state.deviceId)
            if (localConsent != null) {
                out.consents[state.deviceId] = localConsent.deepCopy()
            }
            out
        }.toMutableList()

        state.consequences = merged.consequences.map { it.deepCopy() }.toMutableList()
        state.requests = merged.requests.map { it.deepCopy() }.toMutableList()
        state.submissions = merged.submissions.map { it.deepCopy() }.toMutableList()
        state.routines = merged.routines.map { it.deepCopy() }.toMutableList()
        state.goals = merged.goals.map { it.deepCopy() }.toMutableList()
        state.letters = merged.letters.map { it.deepCopy() }.toMutableList()
        state.reviewPlan = merged.reviewPlan.deepCopy()
        LedgerProgress.assignLedgerOwners(state)
        LedgerProgress.reconcileConsequencePoints(state)
        state.members = merged.members.mapValues { it.value.deepCopy() }.toMutableMap()
        val selfUpdated = max(now, state.members[state.deviceId]?.updatedAt ?: 0L)
        PupCore.touchMember(state, selfUpdated)
        PupCore.settleRoles(state, now)
        return state
    }

    fun applyData(state: PupState, data: ValidatedData, now: Long): PupState {
        state.profile = data.profile.deepCopy()
        state.settings = data.settings.deepCopy()
        state.tasks = data.tasks.map { it.deepCopy() }.toMutableList()
        state.ledger = data.ledger.map { it.deepCopy() }.toMutableList()
        state.rewards = data.rewards.map { it.deepCopy() }.toMutableList()
        state.activity = data.activity.map { it.deepCopy() }.toMutableList()
        state.checkins = data.checkins.map { it.deepCopy() }.toMutableList()
        state.notes = data.notes.map { it.deepCopy() }.toMutableList()
        state.agreements = data.agreements.map { it.deepCopy() }.toMutableList()
        state.consequences = data.consequences.map { it.deepCopy() }.toMutableList()
        state.requests = data.requests.map { it.deepCopy() }.toMutableList()
        state.submissions = data.submissions.map { it.deepCopy() }.toMutableList()
        state.routines = data.routines.map { it.deepCopy() }.toMutableList()
        state.goals = data.goals.map { it.deepCopy() }.toMutableList()
        state.letters = data.letters.map { it.deepCopy() }.toMutableList()
        state.reviewPlan = data.reviewPlan.deepCopy()
        LedgerProgress.assignLedgerOwners(state)
        PupCore.touchMember(state, now)
        PupCore.settleRoles(state, now)
        return state
    }

    fun applyNativeActions(state: PupState, actions: List<QueuedNativeAction>, ctx: PupContext): Int {
        var applied = 0
        for (a in actions) {
            if (a.type == "complete" && PupCore.completeTask(state, a.taskId, ctx.copy(now = a.at)).ok) {
                applied++
            }
        }
        return applied
    }

    // ---- Book Management ----

    fun relKey(state: PupState?): String = state?.partner?.deviceId ?: ""

    fun newBook(state: PupState): PupBook {
        val book = PupBook(deviceId = state.deviceId)
        val pid = state.partner?.deviceId
        if (!pid.isNullOrEmpty()) {
            book.rels[pid] = state
            book.order.add(pid)
        } else {
            book.solo = state
        }
        return book
    }

    fun bookStates(book: PupBook): List<PupState> {
        val list = book.order.mapNotNull { book.rels[it] }
        return list.ifEmpty { listOfNotNull(book.solo) }
    }

    fun addRel(book: PupBook, partnerId: String, role: String?, now: Long): PupState? {
        if (!PupConstants.ID_RE.matches(partnerId) || partnerId == book.deviceId) return null
        book.rels[partnerId]?.let { return it }
        if (book.order.size >= PupConstants.MAX_PARTNERS) return null
        val st: PupState
        if (book.solo != null && book.order.isEmpty()) {
            st = book.solo!!
            book.solo = null
        } else {
            val from = bookStates(book).firstOrNull()
            st = PupCore.createState(now = now, deviceId = book.deviceId, empty = true)
            if (from != null) {
                st.profile = from.profile.deepCopy()
                st.settings = from.settings.deepCopy()
            }
        }
        if (role != null && role in PupConstants.ROLES && PupCore.roleLock(st) == null) {
            st.profile.role = role
        }
        PupCore.touchMember(st, now)
        book.rels[partnerId] = st
        book.order.add(partnerId)
        return st
    }

    fun removeRel(book: PupBook, partnerId: String, now: Long): PupState? {
        val st = book.rels.remove(partnerId) ?: return null
        book.order.removeAll { it == partnerId }
        if (book.order.isEmpty()) {
            PupCore.forgetPartner(st, now)
            book.solo = st
        }
        return st
    }

    fun shareProfile(book: PupBook, from: PupState, now: Long): List<String> {
        val changed = mutableListOf<String>()
        fun profileKey(st: PupState) =
            JsonCodec.profileToJson(from.profile).apply { put("role", "") }.toString() + "|" +
                JsonCodec.settingsToJson(from.settings).toString()
        fun stateKey(st: PupState) =
            JsonCodec.profileToJson(st.profile).apply { put("role", "") }.toString() + "|" +
                JsonCodec.settingsToJson(st.settings).toString()

        val want = profileKey(from)
        val targets = book.order.mapNotNull { book.rels[it] } + listOfNotNull(book.solo)
        for (st in targets) {
            if (st === from || stateKey(st) == want) continue
            val keptRole = st.profile.role
            st.profile = from.profile.deepCopy().apply { role = keptRole }
            st.settings = from.settings.deepCopy()
            PupCore.touchMember(st, now)
            st.partner?.deviceId?.let { changed.add(it) }
        }
        return changed
    }

    // ---- Invite Link Helpers ----

    private val INVITE_CODE_RE = Regex("PUPI1\\.[A-Za-z0-9_-]+")
    private val JOIN_QUERY_RE = Regex("puptracker://join\\?([^\\s#]*)")
    private val IPV4_RE = Regex("^(\\d+)\\.(\\d+)\\.\\d+\\.\\d+(?::\\d+)?$")
    private val IPV6_PRIVATE_RE = Regex("^\\[(f[cd]|fe[89ab])", RegexOption.IGNORE_CASE)

    fun inviteHints(text: String?): InviteHints? {
        if (text.isNullOrEmpty()) return null
        val m = INVITE_CODE_RE.find(text) ?: return null
        var name = ""
        var role = ""
        val q = JOIN_QUERY_RE.find(text)
        if (q != null) {
            for (part in q.groupValues[1].split('&')) {
                val eq = part.indexOf('=')
                if (eq < 0) continue
                val v = try { URLDecoder.decode(part.substring(eq + 1), "UTF-8") } catch (_: Exception) { continue }
                when (part.substring(0, eq)) {
                    "r" -> if (v in PupConstants.ROLES) role = v
                    "n" -> name = v.replace(Regex("[\\u0000-\\u001f\\u007f]"), "").trim().take(PupLimits.NAME)
                }
            }
        }
        return InviteHints(m.value, name, role)
    }

    fun inviteLink(code: String, role: String, name: String): String {
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
        return "puptracker://join?i=$code&r=${enc(role)}&n=${enc(name)}"
    }

    fun homeOnlyRelay(r: String?): Boolean {
        val raw = r.orEmpty()
        val m = IPV4_RE.matchEntire(raw) ?: return IPV6_PRIVATE_RE.containsMatchIn(raw)
        val a = m.groupValues[1].toIntOrNull() ?: return false
        val b = m.groupValues[2].toIntOrNull() ?: return false
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }

    fun relayForLinks(list: List<String>): String =
        list.firstOrNull { it.isNotEmpty() && !it.startsWith("[") && !homeOnlyRelay(it) } ?: ""

    fun buildShareInviteMessage(code: String, role: String, name: String, relays: List<String>): String {
        val from = if (name.isNotBlank()) " from $name" else ""
        val app = inviteLink(code, role, name)
        val relay = relayForLinks(relays)
        return if (relay.isNotEmpty()) {
            "Pup Tracker invite$from. Tap to join: http://$relay/open#$app\nWorks once, for 15 minutes. If the link doesn't open the app, copy this message and open Pup Tracker."
        } else {
            "Pup Tracker invite$from. Copy this whole message, then open Pup Tracker: it finds the invite by itself. Works once, for 15 minutes.\n$app"
        }
    }
}
