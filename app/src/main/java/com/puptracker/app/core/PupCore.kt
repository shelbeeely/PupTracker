package com.puptracker.app.core

data class OpResult<T>(
    val ok: Boolean,
    val value: T? = null,
    val errors: List<FieldError> = emptyList(),
    val reason: String = "",
    val points: Int = 0,
    val next: PupTask? = null
)

data class RoutineBonusEvent(val routine: Routine, val days: Int, val points: Int, val forWho: String)
data class ProcessRoutinesResult(val changed: Boolean, val bonuses: List<RoutineBonusEvent>)

object PupCore {

    val NOT_OWNER = listOf(FieldError("_", "Only the owner can do this. Send a request instead."))

    fun avatarLook(p: Profile?, roleOverride: String? = null): AvatarLook {
        val r = roleOverride ?: p?.role ?: "solo"
        val rawFrame = p?.frame ?: "auto"
        val frame = if (rawFrame in PupConstants.AVATAR_FRAMES && rawFrame != "auto") rawFrame
        else if (r == "organizer") "ring" else "collar"
        return AvatarLook(
            emoji = p?.avatar?.takeIf { it in PupConstants.ALL_AVATARS } ?: "🐶",
            photo = p?.photo?.takeIf { Validation.validPhoto(it) } ?: "",
            color = p?.collar?.takeIf { it in PupConstants.COLLARS } ?: "pink",
            frame = frame,
            badge = p?.badge?.takeIf { it in PupConstants.AVATAR_BADGES } ?: ""
        )
    }

    fun avatarLookFromMember(m: Member?, roleOverride: String? = null): AvatarLook {
        val r = roleOverride ?: m?.role ?: "solo"
        val rawFrame = m?.frame ?: "auto"
        val frame = if (rawFrame in PupConstants.AVATAR_FRAMES && rawFrame != "auto") rawFrame
        else if (r == "organizer") "ring" else "collar"
        return AvatarLook(
            emoji = m?.avatar?.takeIf { it in PupConstants.ALL_AVATARS } ?: "🐶",
            photo = m?.photo?.takeIf { Validation.validPhoto(it) } ?: "",
            color = m?.collar?.takeIf { it in PupConstants.COLLARS } ?: "pink",
            frame = frame,
            badge = m?.badge?.takeIf { it in PupConstants.AVATAR_BADGES } ?: ""
        )
    }

    fun defaultRewards(now: Long, by: String): MutableList<PupReward> = mutableListOf(
        PupReward("r-starter-playtime", "Bonus playtime", "🦴", 25, "Choose a favorite game or activity.", now, by, false),
        PupReward("r-starter-playlist", "Pick the playlist", "🎀", 15, "Be the DJ for the evening.", now, by, false),
        PupReward("r-starter-cozy", "Cozy-time choice", "🐾", 30, "Choose a relaxing shared activity.", now, by, false)
    )

    fun demoTasks(now: Long, by: String): MutableList<PupTask> {
        val today = DateRecurrence.dateKey(now)
        fun mk(key: String, title: String, time: String, points: Int, note: String, freq: String): PupTask {
            val due = "${today}T$time"
            return PupTask(
                id = "t-starter-$key",
                title = title,
                due = due,
                points = points,
                note = note,
                repeat = DateRecurrence.defaultRepeat(freq, due),
                proof = null,
                seriesId = "s-starter-$key",
                createdAt = now,
                updatedAt = now,
                updatedBy = by,
                deleted = false
            )
        }
        return mutableListOf(
            mk("morning", "Morning routine", "08:00", 10, "Start the day gently.", "daily"),
            mk("tidy", "Tidy your space", "17:30", 15, "A little progress is enough.", "none"),
            mk("evening", "Evening check-in", "20:00", 10, "Share how the day went.", "daily")
        )
    }

    fun memberFromProfile(p: Profile, s: Settings, now: Long): Member = Member(
        name = p.name,
        role = p.role,
        avatar = p.avatar,
        paused = s.paused,
        updatedAt = now,
        collar = p.collar,
        frame = p.frame,
        badge = p.badge,
        photo = p.photo
    )

    fun touchMember(state: PupState, now: Long) {
        state.members[state.deviceId] = memberFromProfile(state.profile, state.settings, now)
    }

    fun createState(now: Long = System.currentTimeMillis(), deviceId: String = CoreHelpers.newId("d"), empty: Boolean = false): PupState {
        val profile = Profile()
        val settings = Settings()
        val members = linkedMapOf(deviceId to memberFromProfile(profile, settings, now))
        return PupState(
            deviceId = deviceId,
            profile = profile,
            settings = settings,
            tasks = if (empty) mutableListOf() else demoTasks(now, deviceId),
            rewards = defaultRewards(now, deviceId),
            members = members
        )
    }

    // ---- Roles ----

    fun roleLock(state: PupState): RoleLock? {
        val p = state.partner ?: return null
        val l = p.lock ?: return null
        val pair = setOf(state.deviceId, p.deviceId)
        return if (l.owner != l.pup && l.owner in pair && l.pup in pair) l else null
    }

    fun roleOf(state: PupState, id: String): String {
        val lock = roleLock(state)
        if (lock != null) return when (id) {
            lock.owner -> "organizer"
            lock.pup -> "participant"
            else -> "solo"
        }
        if (id == state.deviceId) return state.profile.role
        val m = state.members[id]
        if (m != null && m.role in PupConstants.ROLES) return m.role
        return state.partner?.takeIf { it.deviceId == id }?.role ?: "solo"
    }

    fun roles(state: PupState): RoleSummary {
        val partner = state.partner ?: return RoleSummary("solo", null, state.deviceId)
        val me = state.deviceId
        val them = partner.deviceId
        val a = roleOf(state, me)
        val b = roleOf(state, them)
        if (a == "organizer" && b == "participant") return RoleSummary("owner-pup", me, them)
        if (a == "participant" && b == "organizer") return RoleSummary("owner-pup", them, me)
        return RoleSummary("equal", null, null)
    }

    fun settleRoles(state: PupState, now: Long): Boolean {
        val p = state.partner ?: return false
        if (roleLock(state) == null) {
            val r = roles(state)
            if (r.mode != "owner-pup" || r.owner == null || r.pup == null) return false
            p.lock = RoleLock(r.owner, r.pup, now)
        }
        val mine = roleOf(state, state.deviceId)
        if (state.profile.role != mine) {
            state.profile.role = mine
            touchMember(state, now)
        }
        return true
    }

    fun roleChangeBlocked(state: PupState): String =
        if (roleLock(state) != null) "Roles stay as they are while you're paired. To change them, unlink in Settings and pair again." else ""

    fun forgetPartner(state: PupState, now: Long) {
        state.partner = null
        state.profile.role = "solo"
        touchMember(state, now)
    }

    fun earnerFor(state: PupState, by: String): String {
        val r = roles(state)
        return if (r.mode == "owner-pup" && r.pup != null) r.pup else by
    }

    fun pointsPerson(state: PupState): String = earnerFor(state, state.deviceId)

    fun canManage(state: PupState, by: String): Boolean {
        val r = roles(state)
        return r.mode != "owner-pup" || r.owner == by
    }

    fun consentMembers(state: PupState): List<String> {
        val p = state.partner
        return if (p != null && p.deviceId.isNotEmpty() && p.deviceId != state.deviceId) {
            listOf(state.deviceId, p.deviceId)
        } else {
            listOf(state.deviceId)
        }
    }

    fun memberNameOf(state: PupState, id: String): String =
        state.members[id]?.name?.ifEmpty { null }
            ?: state.partner?.takeIf { it.deviceId == id }?.name?.ifEmpty { null }
            ?: "Your partner"

    // ---- Tasks ----

    fun findTask(state: PupState, id: String): PupTask? = state.tasks.find { it.id == id && !it.deleted }

    fun addTask(
        state: PupState,
        title: String,
        due: String,
        points: Any?,
        note: String,
        repeat: Any?,
        proof: ProofSpec?,
        ctx: PupContext
    ): OpResult<PupTask> {
        if (!canManage(state, ctx.by)) return OpResult(false, errors = NOT_OWNER)
        val v = Validation.validateTaskInput(title, due, points, note, repeat, proof)
        if (!v.ok || v.value == null) return OpResult(false, errors = v.errors)
        val valRes = v.value
        val r = roles(state)
        val task = PupTask(
            id = CoreHelpers.newId("t"),
            title = valRes.title,
            due = valRes.due,
            points = valRes.points,
            note = valRes.note,
            repeat = valRes.repeat,
            proof = valRes.proof,
            assignee = if (r.mode == "owner-pup") r.pup else null,
            seriesId = CoreHelpers.newId("s"),
            createdAt = ctx.now,
            updatedAt = ctx.now,
            updatedBy = ctx.by,
            deleted = false
        )
        state.tasks.add(task)
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "task-added", task.id, task.title)
        return OpResult(true, value = task)
    }

    fun updateTask(
        state: PupState,
        id: String,
        title: String,
        due: String,
        points: Any?,
        note: String,
        repeat: Any?,
        proof: ProofSpec?,
        ctx: PupContext
    ): OpResult<PupTask> {
        if (!canManage(state, ctx.by)) return OpResult(false, errors = NOT_OWNER)
        val task = findTask(state, id) ?: return OpResult(false, errors = listOf(FieldError("id", "Task not found.")))
        val v = Validation.validateTaskInput(title, due, points, note, repeat, proof)
        if (!v.ok || v.value == null) return OpResult(false, errors = v.errors)
        val valRes = v.value
        val startChanged = task.due.take(10) != valRes.due.take(10) || task.repeat.freq != valRes.repeat.freq
        val keptStart = if (!startChanged && task.repeat.start.isNotEmpty() && (repeat !is RepeatRule || repeat.start.isEmpty())) {
            valRes.repeat.copy(start = task.repeat.start)
        } else valRes.repeat
        task.title = valRes.title
        task.due = valRes.due
        task.points = valRes.points
        task.note = valRes.note
        task.repeat = keptStart
        task.proof = valRes.proof
        task.updatedAt = ctx.now
        task.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "task-edited", task.id, task.title)
        return OpResult(true, value = task)
    }

    fun deleteTask(state: PupState, id: String, ctx: PupContext): OpResult<PupTask> {
        if (!canManage(state, ctx.by)) return OpResult(false, errors = NOT_OWNER)
        val task = findTask(state, id) ?: return OpResult(false)
        task.deleted = true
        task.updatedAt = ctx.now
        task.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "task-deleted", task.id, task.title)
        return OpResult(true, value = task)
    }

    fun addNextOccurrence(state: PupState, task: PupTask, ctx: PupContext): PupTask? {
        val nd = DateRecurrence.nextDue(task, ctx.now) ?: return null
        if (state.tasks.any { !it.deleted && it.seriesId == task.seriesId && it.due == nd }) return null
        val next = task.copy(
            id = CoreHelpers.newId("t"),
            due = nd,
            repeat = task.repeat.copy(days = task.repeat.days.toList()),
            createdAt = ctx.now,
            updatedAt = ctx.now,
            updatedBy = ctx.by,
            deleted = false
        )
        state.tasks.add(next)
        return next
    }

    fun completeTask(state: PupState, id: String, ctx: PupContext): OpResult<PupTask> {
        val task = findTask(state, id) ?: return OpResult(false, reason = "missing")
        val folded = LedgerProgress.foldLedger(state.ledger)
        if (folded.done.containsKey(id)) return OpResult(false, reason = "already-done")
        val failed = folded.failed[id]
        if (failed != null && ctx.now >= failed.at) return OpResult(false, reason = "missed")
        if (needsProof(task) && !ctx.proofOk && !canSkipProof(state, ctx.by)) return OpResult(false, reason = "proof")
        val pend = pendingSubmission(state, id)
        if (pend != null && !ctx.proofOk) closeSubmission(pend, "approved", "", ctx)
        val earner = task.assignee ?: ctx.earner ?: earnerFor(state, ctx.by)
        state.ledger.add(
            LedgerEntry(
                id = CoreHelpers.newId("l"),
                type = "complete",
                taskId = id,
                title = task.title,
                points = task.points,
                at = ctx.now,
                by = ctx.by,
                `for` = earner,
                due = task.due
            )
        )
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "task-completed", id, task.title)
        val next = addNextOccurrence(state, task, ctx)
        return OpResult(true, value = task, points = task.points, next = next)
    }

    fun reopenTask(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        val folded = LedgerProgress.foldLedger(state.ledger)
        val c = folded.done[id]
        val task = state.tasks.find { it.id == id }
        if (c == null || task == null) return OpResult(false, reason = "not-done")
        state.ledger.add(
            LedgerEntry(
                id = CoreHelpers.newId("l"),
                type = "reopen",
                taskId = id,
                title = task.title,
                points = -c.points,
                at = maxOf(ctx.now, c.at),
                by = ctx.by,
                `for` = LedgerProgress.forOf(c)
            )
        )
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "task-reopened", id, task.title)
        return OpResult(true, points = c.points)
    }

    fun visibleTasks(state: PupState): VisibleTasksResult {
        val folded = LedgerProgress.foldLedger(state.ledger)
        fun sortKey(t: PupTask) = if (DateRecurrence.parseLocal(t.due) != null) t.due else "9999"
        val live = state.tasks.filter { !it.deleted }
        val open = live.filter { it.routineId == null && !folded.done.containsKey(it.id) && !folded.failed.containsKey(it.id) }
            .sortedBy { sortKey(it) }
        val done = live.filter { it.routineId == null && folded.done.containsKey(it.id) }
            .sortedByDescending { folded.done[it.id]?.at ?: 0L }
        val missed = live.filter { folded.failed.containsKey(it.id) }
            .sortedByDescending { folded.failed[it.id]?.at ?: 0L }
        return VisibleTasksResult(open, done, missed, folded)
    }

    // ---- Proof ----

    fun needsProof(task: PupTask?): Boolean {
        val p = task?.proof ?: return false
        return p.photos > 0 || p.voice
    }

    fun proofLabel(p: ProofSpec?): String {
        if (p == null) return ""
        val parts = mutableListOf<String>()
        if (p.photos > 0) parts.add(if (p.photos == 1) "a photo" else "${p.photos} photos")
        if (p.voice) parts.add("a voice recording")
        return parts.joinToString(" + ")
    }

    fun proofReviewer(state: PupState, by: String): String? {
        val r = roles(state)
        return when (r.mode) {
            "owner-pup" -> r.owner
            "equal" -> consentMembers(state).firstOrNull { it != by }
            else -> null
        }
    }

    fun canReviewProof(state: PupState, sub: ProofSubmission, by: String): Boolean {
        val rv = proofReviewer(state, sub.by)
        return rv != null && rv == by && sub.by != by
    }

    fun latestSubmission(state: PupState, taskId: String): ProofSubmission? {
        var best: ProofSubmission? = null
        for (x in state.submissions) {
            if (x.deleted || x.taskId != taskId) continue
            if (best == null || x.at > best.at || (x.at == best.at && x.id > best.id)) best = x
        }
        return best
    }

    fun pendingSubmission(state: PupState, taskId: String): ProofSubmission? =
        latestSubmission(state, taskId)?.takeIf { it.status == "pending" }

    fun handedInOnTime(state: PupState, task: PupTask): Boolean {
        val limit = (DateRecurrence.toMillis(task.due) ?: return false) + PupConstants.MISS_GRACE_MS
        return state.submissions.any { !it.deleted && it.taskId == task.id && it.status != "withdrawn" && it.at <= limit }
    }

    fun canHandIn(state: PupState, task: PupTask, by: String): Boolean {
        val r = roles(state)
        return r.mode != "owner-pup" || (task.assignee ?: r.pup) == by
    }

    fun canSkipProof(state: PupState, by: String): Boolean {
        val r = roles(state)
        return r.mode == "owner-pup" && r.owner == by
    }

    fun closeSubmission(sub: ProofSubmission, status: String, reply: String, ctx: PupContext) {
        sub.status = status
        sub.reply = CoreHelpers.cleanText(reply, PupLimits.PROOF_NOTE)
        sub.reviewedAt = ctx.now
        sub.reviewedBy = ctx.by
        sub.updatedAt = maxOf(ctx.now, sub.updatedAt + 1)
        sub.updatedBy = ctx.by
    }

    fun submitProof(
        state: PupState,
        taskId: String,
        photosRaw: List<String>,
        audioRaw: String?,
        noteRaw: String?,
        ctx: PupContext
    ): OpResult<ProofSubmission> {
        fun no(msg: String) = OpResult<ProofSubmission>(false, errors = listOf(FieldError("_", msg)))
        val task = findTask(state, taskId) ?: return no("That task is gone.")
        if (!needsProof(task)) return no("This task doesn't need proof.")
        if (!canHandIn(state, task, ctx.by)) return no("The pup hands in proof for their own tasks.")
        val folded = LedgerProgress.foldLedger(state.ledger)
        if (folded.done.containsKey(taskId)) return no("This task is already done.")
        if (folded.failed.containsKey(taskId)) return no("This task was missed, so it's locked.")
        if (pendingSubmission(state, taskId) != null) return no("This is already waiting to be checked.")

        val photos = photosRaw.filter { PupConstants.PHOTO_ID_RE.matches(it) }.distinct().toMutableList()
        if (photos.size > PupLimits.PROOF_PHOTOS_MAX) return no("Up to ${PupLimits.PROOF_PHOTOS_MAX} photos.")
        val audio = audioRaw?.takeIf { PupConstants.AUDIO_ID_RE.matches(it) } ?: ""
        val reqPhotos = task.proof?.photos ?: 0
        val short = reqPhotos - photos.size
        if (short > 0) return no(if (short == 1) "Add one more photo." else "Add $short more photos.")
        if (task.proof?.voice == true && audio.isEmpty()) return no("Record your voice message first.")

        val sub = ProofSubmission(
            id = CoreHelpers.newId("pf"),
            taskId = taskId,
            title = task.title,
            at = ctx.now,
            by = ctx.by,
            photos = photos,
            audio = audio,
            note = CoreHelpers.cleanText(noteRaw, PupLimits.PROOF_NOTE),
            status = "pending",
            updatedAt = ctx.now,
            updatedBy = ctx.by
        )
        state.submissions.add(sub)
        state.submissions = Validation.trimNewest(state.submissions, PupLimits.SUBMISSIONS, { it.at }, { it.id })
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "proof-sent", taskId, task.title)
        if (proofReviewer(state, sub.by) == null) {
            closeSubmission(sub, "approved", "", ctx)
            val c = completeTask(state, taskId, ctx.copy(proofOk = true))
            return OpResult(true, value = sub, points = c.points, next = c.next, reason = if (c.ok) "completed" else "")
        }
        return OpResult(true, value = sub)
    }

    fun reviewProof(
        state: PupState,
        subId: String,
        approve: Boolean,
        reply: String?,
        ctx: PupContext
    ): OpResult<ProofSubmission> {
        fun no(msg: String) = OpResult<ProofSubmission>(false, errors = listOf(FieldError("_", msg)))
        val sub = state.submissions.find { it.id == subId && !it.deleted }
        if (sub == null || sub.status != "pending") return no("This has already been checked.")
        if (!canReviewProof(state, sub, ctx.by)) {
            return no(if (roles(state).mode == "owner-pup") "Only the owner checks proof." else "The other person checks your proof.")
        }
        var points = 0
        var next: PupTask? = null
        if (approve) {
            val task = findTask(state, sub.taskId) ?: return no("That task was deleted.")
            settleHandIns(state, ctx)
            if (!LedgerProgress.foldLedger(state.ledger).done.containsKey(task.id)) {
                val earner = if (roles(state).mode == "owner-pup") null else sub.by
                val c = completeTask(state, task.id, ctx.copy(proofOk = true, earner = earner))
                if (!c.ok) {
                    return no(if (c.reason == "missed") "This task was missed, so it's locked. Forgive it first." else "This task can't be completed right now.")
                }
                points = c.points
                next = c.next
            }
        }
        closeSubmission(sub, if (approve) "approved" else "returned", reply ?: "", ctx)
        LedgerProgress.addActivity(state, ctx.now, ctx.by, if (approve) "proof-approved" else "proof-returned", sub.taskId, sub.title)
        return OpResult(true, value = sub, points = points, next = next)
    }

    fun withdrawProof(state: PupState, subId: String, ctx: PupContext): OpResult<ProofSubmission> {
        val sub = state.submissions.find { it.id == subId && !it.deleted }
        if (sub == null || sub.by != ctx.by || sub.status != "pending") return OpResult(false)
        closeSubmission(sub, "withdrawn", "", ctx)
        sub.reviewedAt = 0L
        sub.reviewedBy = ""
        return OpResult(true, value = sub)
    }

    fun proofToReview(state: PupState, by: String): List<ProofSubmission> =
        state.submissions
            .filter { !it.deleted && it.status == "pending" && canReviewProof(state, it, by) && findTask(state, it.taskId) != null }
            .sortedBy { it.at }

    fun proofKeepIds(state: PupState, now: Long): List<String> {
        val out = mutableListOf<String>()
        for (x in state.submissions) {
            val refAt = if (x.reviewedAt > 0) x.reviewedAt else x.updatedAt
            if (x.deleted || (x.status != "pending" && refAt < now - PupConstants.PROOF_KEEP_MS)) continue
            out.addAll(x.photos)
            if (x.audio.isNotEmpty()) out.add(x.audio)
        }
        return out
    }

    fun proofMediaIds(subs: List<ProofSubmission>): List<String> = buildList {
        for (x in subs) {
            addAll(x.photos)
            if (x.audio.isNotEmpty()) add(x.audio)
        }
    }

    fun settleHandIns(state: PupState, ctx: PupContext) {
        val folded = LedgerProgress.foldLedger(state.ledger)
        for ((taskId, miss) in folded.failed) {
            val t = state.tasks.find { it.id == taskId } ?: continue
            if (!handedInOnTime(state, t) || state.ledger.any { it.id == "l-exc-$taskId" }) continue
            state.ledger.add(
                LedgerEntry(
                    id = "l-exc-$taskId",
                    type = "excuse",
                    taskId = taskId,
                    title = CoreHelpers.cleanText("Handed in on time: ${t.title}", 140),
                    points = 0,
                    at = miss.at,
                    by = ctx.by,
                    `for` = LedgerProgress.forOf(miss),
                    due = t.due
                )
            )
        }
    }

    // ---- Routines ----

    fun findRoutine(state: PupState, id: String): Routine? = state.routines.find { it.id == id && !it.deleted }

    fun saveRoutine(
        state: PupState,
        id: String?,
        title: String,
        emoji: String,
        days: List<Int>,
        byTime: String,
        bonus: Any?,
        steps: List<Validation.RoutineStepInput>,
        active: Boolean,
        ctx: PupContext
    ): OpResult<Routine> {
        if (!canManage(state, ctx.by)) return OpResult(false, errors = NOT_OWNER)
        val v = Validation.validateRoutineInput(title, emoji, days, byTime, bonus, steps, active)
        if (!v.ok || v.value == null) return OpResult(false, errors = v.errors)
        val valRes = v.value
        var r = id?.let { findRoutine(state, it) }
        if (id != null && r == null) return OpResult(false, errors = listOf(FieldError("title", "Routine not found.")))
        if (r == null) {
            if (state.routines.count { !it.deleted } >= PupLimits.ROUTINES) {
                return OpResult(false, errors = listOf(FieldError("title", "Too many routines.")))
            }
            r = Routine(
                id = CoreHelpers.newId("rt"),
                title = valRes.title,
                emoji = valRes.emoji,
                days = valRes.days,
                by = valRes.by,
                bonus = valRes.bonus,
                steps = valRes.steps,
                active = valRes.active,
                start = DateRecurrence.dateKey(ctx.now),
                createdAt = ctx.now,
                createdBy = ctx.by,
                updatedAt = ctx.now,
                updatedBy = ctx.by,
                deleted = false
            )
            state.routines.add(r)
        } else {
            r.title = valRes.title
            r.emoji = valRes.emoji
            r.days = valRes.days
            r.by = valRes.by
            r.bonus = valRes.bonus
            r.steps = valRes.steps
            r.active = valRes.active
            r.updatedAt = maxOf(ctx.now, r.updatedAt + 1)
            r.updatedBy = ctx.by
        }
        LedgerProgress.addActivity(state, ctx.now, ctx.by, if (id != null) "routine-edited" else "routine-added", r.id, r.title)
        syncRoutineTasks(state, ctx)
        return OpResult(true, value = r)
    }

    fun deleteRoutine(state: PupState, id: String, ctx: PupContext): OpResult<Unit> {
        if (!canManage(state, ctx.by)) return OpResult(false, errors = NOT_OWNER)
        val r = findRoutine(state, id) ?: return OpResult(false)
        r.deleted = true
        r.updatedAt = maxOf(ctx.now, r.updatedAt + 1)
        r.updatedBy = ctx.by
        LedgerProgress.addActivity(state, ctx.now, ctx.by, "routine-deleted", id, r.title)
        syncRoutineTasks(state, ctx)
        return OpResult(true)
    }

    fun routineTaskId(r: Routine, key: String, step: RoutineStep): String =
        "t-rt-${r.id.drop(3)}-${key.replace("-", "")}-${step.id}"

    fun routineScheduled(r: Routine, key: String): Boolean {
        val c = DateRecurrence.parseDateKey(key) ?: return false
        return !r.deleted && r.active && key >= r.start && DateRecurrence.weekday(c) in r.days
    }

    fun syncRoutineTasks(state: PupState, ctx: PupContext): Boolean {
        if (state.routines.isEmpty()) return false
        val folded = LedgerProgress.foldLedger(state.ledger)
        val r0 = roles(state)
        val todayC = DateRecurrence.parseDateKey(DateRecurrence.dateKey(ctx.now))!!
        val keys = listOf(DateRecurrence.civilKey(todayC), DateRecurrence.civilKey(DateRecurrence.addDays(todayC, 1)))
        val byId = state.tasks.associateByTo(linkedMapOf()) { it.id }
        val handedIn = state.submissions.asSequence().filter { !it.deleted }.map { it.taskId }.toHashSet()
        fun settled(x: PupTask) = folded.done.containsKey(x.id) || folded.handled.contains(x.id) || x.id in handedIn

        var changed = false
        for (r in state.routines) {
            val want = linkedMapOf<String, Pair<String, RoutineStep>>()
            for (key in keys) {
                if (routineScheduled(r, key)) {
                    for (step in r.steps) want[routineTaskId(r, key, step)] = key to step
                }
            }
            for ((tid, pair) in want) {
                val (key, step) = pair
                val due = "${key}T${r.by}"
                val note = "${r.emoji} ${r.title}"
                val ex = byId[tid]
                if (ex == null) {
                    val task = PupTask(
                        id = tid,
                        title = step.title,
                        due = due,
                        points = step.points,
                        note = note,
                        repeat = DateRecurrence.defaultRepeat("none", due),
                        proof = step.proof?.copy(),
                        assignee = if (r0.mode == "owner-pup") r0.pup else null,
                        routineId = r.id,
                        seriesId = "s-${r.id}-${step.id}",
                        createdAt = ctx.now,
                        updatedAt = ctx.now,
                        updatedBy = ctx.by,
                        deleted = false
                    )
                    state.tasks.add(task)
                    byId[tid] = task
                    changed = true
                    continue
                }
                if (settled(ex)) continue
                if (ex.deleted && ex.updatedAt >= r.updatedAt) continue
                val differs = ex.deleted || ex.title != step.title || ex.due != due || ex.points != step.points || ex.note != note || ex.proof != step.proof
                if (differs) {
                    ex.title = step.title
                    ex.due = due
                    ex.points = step.points
                    ex.note = note
                    ex.proof = step.proof?.copy()
                    ex.deleted = false
                    ex.updatedAt = maxOf(ctx.now, ex.updatedAt + 1)
                    ex.updatedBy = ctx.by
                    changed = true
                }
            }
            for (x in state.tasks) {
                if (x.routineId != r.id || x.deleted || want.containsKey(x.id) || x.due.take(10) !in keys || settled(x)) continue
                x.deleted = true
                x.updatedAt = maxOf(ctx.now, x.updatedAt + 1)
                x.updatedBy = ctx.by
                changed = true
            }
        }
        return changed
    }

    fun routinePerson(state: PupState): String? {
        val r = roles(state)
        return when (r.mode) {
            "owner-pup" -> r.pup
            "solo" -> state.deviceId
            else -> null
        }
    }

    fun daysOff(state: PupState, who: String?, now: Long): Set<String> {
        val out = hashSetOf<String>()
        if (who == null) return out
        for (c in state.checkins) {
            if (!c.deleted && c.by == who && (c.color == "yellow" || c.color == "red")) {
                out.add(DateRecurrence.dateKey(c.at))
            }
        }
        val marks = state.activity.filter { it.by == who && (it.type == "paused" || it.type == "resumed") }.sortedBy { it.at }
        val pausedNow = if (who == state.deviceId) state.settings.paused else state.members[who]?.paused == true
        var from: Long? = null
        fun span(a: Long, b: Long) {
            val startC = DateRecurrence.parseDateKey(DateRecurrence.dateKey(a)) ?: return
            val end = DateRecurrence.dateKey(b)
            for (i in 0 until 400) {
                val key = DateRecurrence.civilKey(DateRecurrence.addDays(startC, i))
                out.add(key)
                if (key >= end) break
            }
        }
        for (a in marks) {
            if (a.type == "paused") {
                if (from == null) from = a.at
            } else if (from != null) {
                span(from, a.at)
                from = null
            }
        }
        if (from != null || pausedNow) {
            val f = from ?: (if (who == state.deviceId) state.settings.pausedAt else now).let { if (it > 0) it else now }
            span(f, now)
        }
        return out
    }

    fun routineStreak(state: PupState, r: Routine, now: Long): RoutineStreak {
        val folded = LedgerProgress.foldLedger(state.ledger)
        val byDay = hashMapOf<String, MutableList<PupTask>>()
        for (t in state.tasks) {
            if (t.deleted || t.routineId != r.id) continue
            byDay.getOrPut(t.due.take(10)) { mutableListOf() }.add(t)
        }
        val off = daysOff(state, routinePerson(state), now)
        val todayKey = DateRecurrence.dateKey(now)
        val start = DateRecurrence.parseDateKey(r.start)
            ?: return RoutineStreak(0, 0, "", 0, 0, "")
        var run = 0
        var best = 0
        var runStart = ""
        var lastBy = ""
        var todayTotal = 0
        var todayDone = 0
        var c = start
        for (i in 0 until 5000) {
            val key = DateRecurrence.civilKey(c)
            if (key > todayKey) break
            if (DateRecurrence.weekday(c) in r.days) {
                val list = byDay[key].orEmpty()
                val doneN = list.count { folded.done.containsKey(it.id) }
                if (key == todayKey) {
                    todayTotal = list.size
                    todayDone = doneN
                }
                if (list.isNotEmpty()) {
                    if (doneN == list.size) {
                        if (run == 0) runStart = key
                        run++
                        best = maxOf(best, run)
                        val last = list.mapNotNull { folded.done[it.id] }.maxByOrNull { it.at }
                        if (last != null) lastBy = LedgerProgress.forOf(last)
                    } else if (key != todayKey) {
                        val excused = list.all { folded.done.containsKey(it.id) || (folded.handled.contains(it.id) && !folded.failed.containsKey(it.id)) }
                        if (!excused && key !in off) {
                            run = 0
                            runStart = ""
                        }
                    }
                }
            }
            c = DateRecurrence.addDays(c, 1)
        }
        return RoutineStreak(run, best, runStart, todayTotal, todayDone, lastBy)
    }

    fun processRoutines(state: PupState, ctx: PupContext): ProcessRoutinesResult {
        val changed = syncRoutineTasks(state, ctx)
        val out = mutableListOf<RoutineBonusEvent>()
        for (r in state.routines) {
            if (r.deleted || r.bonus <= 0) continue
            val s = routineStreak(state, r, ctx.now)
            if (s.current <= 0 || s.runStart.isEmpty()) continue
            val who = routinePerson(state) ?: s.lastBy.ifEmpty { null } ?: continue
            for ((days, times) in PupConstants.STREAK_BONUS) {
                if (s.current < days) continue
                val id = "l-rb-${r.id.drop(3)}-${s.runStart.replace("-", "")}-$days"
                if (state.ledger.any { it.id == id }) continue
                val pts = r.bonus * times
                state.ledger.add(
                    LedgerEntry(
                        id = id,
                        type = "adjust",
                        title = CoreHelpers.cleanText("🔥 $days days in a row: ${r.title}", 140),
                        points = pts,
                        at = ctx.now,
                        by = ctx.by,
                        `for` = who
                    )
                )
                LedgerProgress.addActivity(state, ctx.now, who, "streak-bonus", r.id, "${r.title}: $days days (+$pts pts)")
                out.add(RoutineBonusEvent(r, days, pts, who))
            }
        }
        return ProcessRoutinesResult(changed || out.isNotEmpty(), out)
    }

    fun t2s(t: PupTask): String = t.id.substringAfterLast('-')

    fun routineBoard(state: PupState, now: Long): List<RoutineBoardEntry> {
        val todayKey = DateRecurrence.dateKey(now)
        val folded = LedgerProgress.foldLedger(state.ledger)
        return state.routines.filter { !it.deleted }.map { r ->
            val steps = state.tasks.filter { !it.deleted && it.routineId == r.id && it.due.startsWith(todayKey) }
                .sortedBy { t -> r.steps.indexOfFirst { s -> s.id == t2s(t) } }
            RoutineBoardEntry(
                routine = r,
                today = routineScheduled(r, todayKey),
                steps = steps,
                done = steps.count { folded.done.containsKey(it.id) },
                streak = routineStreak(state, r, now),
                folded = folded
            )
        }.sortedWith { a, b ->
            val cmp = a.routine.by.compareTo(b.routine.by)
            if (cmp != 0) cmp else a.routine.createdAt.compareTo(b.routine.createdAt)
        }
    }
}
