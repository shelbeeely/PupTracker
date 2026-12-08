package com.puptracker.app.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

data class InputResult<T>(
    val ok: Boolean,
    val errors: List<FieldError> = emptyList(),
    val value: T? = null
)

data class ValidatedData(
    val profile: Profile,
    val settings: Settings,
    val tasks: MutableList<PupTask>,
    val ledger: MutableList<LedgerEntry>,
    val rewards: MutableList<PupReward>,
    val activity: MutableList<ActivityEntry>,
    val checkins: MutableList<Checkin>,
    val notes: MutableList<KindNote>,
    val agreements: MutableList<Agreement>,
    val consequences: MutableList<Consequence>,
    val requests: MutableList<PupRequest>,
    val submissions: MutableList<ProofSubmission>,
    val routines: MutableList<Routine>,
    val goals: MutableList<TrainingGoal>,
    val letters: MutableList<SealedLetter>,
    val reviewPlan: ReviewPlan,
    val members: MutableMap<String, Member> = mutableMapOf()
)

data class DataValidationResult(
    val ok: Boolean,
    val errors: List<String> = emptyList(),
    val data: ValidatedData? = null
)

data class SyncValidationResult(
    val ok: Boolean,
    val errors: List<String> = emptyList(),
    val from: String = "",
    val data: ValidatedData? = null
)

object Validation {

    fun validPhoto(p: String?): Boolean =
        p != null && p.length <= PupLimits.PHOTO && PupConstants.PHOTO_RE.matches(p)

    fun normalizeProofObj(raw: Any?): ProofSpec? {
        if (raw !is JSONObject) return null
        val photos = CoreHelpers.clampInt(raw.opt("photos") as? Number, 0, PupLimits.PROOF_PHOTOS_MAX, 0)
        val voice = raw.opt("voice") == true
        return if (photos > 0 || voice) ProofSpec(photos, voice) else null
    }

    fun normalizeProof(p: ProofSpec?): ProofSpec? {
        if (p == null) return null
        val photos = p.photos.coerceIn(0, PupLimits.PROOF_PHOTOS_MAX)
        return if (photos > 0 || p.voice) ProofSpec(photos, p.voice) else null
    }

    fun normalizeRepeat(input: Any?, due: String?): RepeatRule? {
        if (input == null || input === JSONObject.NULL || input == "") {
            return DateRecurrence.defaultRepeat("none", due)
        }
        if (input is String) {
            return if (input in PupConstants.REPEAT_FREQS) DateRecurrence.defaultRepeat(input, due) else null
        }
        if (input is RepeatRule) {
            if (input.freq !in PupConstants.REPEAT_FREQS) return null
            if (input.interval < 1 || input.interval > PupLimits.INTERVAL) return null
            if (input.days.any { it !in 0..6 }) return null
            if (input.until.isNotEmpty() && DateRecurrence.parseDateKey(input.until) == null) return null
            if (input.start.isNotEmpty() && DateRecurrence.parseDateKey(input.start) == null) return null
            val def = DateRecurrence.defaultRepeat(input.freq, due)
            val days = if (input.freq == "weekly" && input.days.isNotEmpty()) input.days.distinct().sorted() else def.days
            val interval = if (input.freq == "weekdays") 1 else input.interval
            return RepeatRule(
                freq = input.freq,
                interval = interval,
                days = days,
                until = input.until,
                start = input.start.ifEmpty { def.start }
            )
        }
        if (input !is JSONObject) return null
        val freq = input.optString("freq", "")
        if (freq !in PupConstants.REPEAT_FREQS) return null
        val rule = DateRecurrence.defaultRepeat(freq, due)
        var interval = rule.interval
        if (input.has("interval") && !input.isNull("interval")) {
            val n = strictInt(input.opt("interval")) ?: return null
            if (n < 1 || n > PupLimits.INTERVAL) return null
            interval = n
        }
        var days = rule.days
        if (input.has("days") && !input.isNull("days")) {
            val arr = input.opt("days") as? JSONArray ?: return null
            val parsed = mutableListOf<Int>()
            for (i in 0 until arr.length()) {
                val d = strictInt(arr.opt(i)) ?: return null
                if (d !in 0..6) return null
                parsed.add(d)
            }
            val uniq = parsed.distinct().sorted()
            if (freq == "weekly" && uniq.isNotEmpty()) days = uniq
        }
        var until = rule.until
        if (input.has("until")) {
            val u = input.optString("until", "")
            if (u.isNotEmpty()) {
                if (DateRecurrence.parseDateKey(u) == null) return null
                until = u
            }
        }
        var start = rule.start
        if (input.has("start")) {
            val s = input.optString("start", "")
            if (s.isNotEmpty()) {
                if (DateRecurrence.parseDateKey(s) == null) return null
                start = s
            }
        }
        if (freq == "weekdays") interval = 1
        return RepeatRule(freq = freq, interval = interval, days = days, until = until, start = start)
    }

    data class TaskInputValue(
        val title: String,
        val due: String,
        val points: Int,
        val note: String,
        val repeat: RepeatRule,
        val proof: ProofSpec?
    )

    fun validateTaskInput(
        titleRaw: String?,
        dueRaw: String?,
        pointsRaw: Any?,
        noteRaw: String?,
        repeatRaw: Any?,
        proofRaw: Any?,
        strict: Boolean = false
    ): InputResult<TaskInputValue> {
        val errors = mutableListOf<FieldError>()
        val title = CoreHelpers.cleanText(titleRaw, PupLimits.TITLE)
        if (title.isEmpty()) errors.add(FieldError("title", "Give the task a name."))
        if (strict && (titleRaw?.length ?: 0) > PupLimits.TITLE) errors.add(FieldError("title", "Title is too long."))
        val due = dueRaw ?: ""
        if (DateRecurrence.parseLocal(due) == null) errors.add(FieldError("due", "Choose a valid date and time."))
        val points: Int = if (strict) {
            val n = strictInt(pointsRaw)
            if (n == null || n < 0 || n > PupLimits.POINTS_MAX) {
                errors.add(FieldError("points", "Points must be 0–${PupLimits.POINTS_MAX}."))
                0
            } else n
        } else {
            val n = asNumber(pointsRaw)
            CoreHelpers.clampInt(n, 0, PupLimits.POINTS_MAX, 0)
        }
        val note = CoreHelpers.cleanText(noteRaw, PupLimits.NOTE)
        if (strict && (noteRaw?.length ?: 0) > PupLimits.NOTE) errors.add(FieldError("note", "Note is too long."))
        val repeat = normalizeRepeat(repeatRaw, due)
        if (repeat == null) errors.add(FieldError("repeat", "Repeat settings are not valid."))
        if (repeat != null && repeat.until.isNotEmpty() && DateRecurrence.parseLocal(due) != null && repeat.until < due.take(10)) {
            errors.add(FieldError("until", "End date must be on or after the due date."))
        }
        val proof: ProofSpec? = when (proofRaw) {
            null, JSONObject.NULL -> null
            is ProofSpec -> normalizeProof(proofRaw)
            is JSONObject -> {
                if (strict) {
                    val ph = strictInt(proofRaw.opt("photos"))
                    val vc = proofRaw.opt("voice")
                    if (ph == null || ph < 0 || ph > PupLimits.PROOF_PHOTOS_MAX || vc !is Boolean) {
                        errors.add(FieldError("proof", "Proof settings are not valid."))
                    }
                }
                normalizeProofObj(proofRaw)
            }
            else -> {
                if (strict) errors.add(FieldError("proof", "Proof settings are not valid."))
                null
            }
        }
        return InputResult(
            ok = errors.isEmpty(),
            errors = errors,
            value = TaskInputValue(title, due, points, note, repeat ?: DateRecurrence.defaultRepeat("none", due), proof)
        )
    }

    data class RewardInputValue(val title: String, val cost: Int, val emoji: String, val description: String)

    fun validateRewardInput(
        titleRaw: String?,
        costRaw: Any?,
        emojiRaw: String?,
        descriptionRaw: String?,
        strict: Boolean = false
    ): InputResult<RewardInputValue> {
        val errors = mutableListOf<FieldError>()
        val title = CoreHelpers.cleanText(titleRaw, PupLimits.REWARD_TITLE)
        if (title.isEmpty()) errors.add(FieldError("title", "Give the reward a name."))
        val strictCost = strictInt(costRaw)
        val numCost = asNumber(costRaw)
        val cost: Int = if (strictCost == null || strictCost < 1 || strictCost > PupLimits.REWARD_COST_MAX) {
            if (strict || numCost == null) {
                errors.add(FieldError("cost", "Cost must be 1–${PupLimits.REWARD_COST_MAX} points."))
                10
            } else CoreHelpers.clampInt(numCost, 1, PupLimits.REWARD_COST_MAX, 10)
        } else strictCost
        val emoji = CoreHelpers.cleanText(emojiRaw?.ifEmpty { "🎁" } ?: "🎁", 8).ifEmpty { "🎁" }
        val description = CoreHelpers.cleanText(descriptionRaw, PupLimits.REWARD_DESCRIPTION)
        return InputResult(errors.isEmpty(), errors, RewardInputValue(title, cost, emoji, description))
    }

    data class CheckinInputValue(
        val color: String,
        val mood: Int,
        val needs: MutableList<String>,
        val note: String,
        val `private`: Boolean
    )

    fun validateCheckinInput(
        colorRaw: String?,
        moodRaw: Any?,
        needsRaw: List<Any?>?,
        needsPresent: Boolean,
        noteRaw: Any?,
        privateRaw: Any?,
        strict: Boolean = false
    ): InputResult<CheckinInputValue> {
        val errors = mutableListOf<FieldError>()
        val color = colorRaw ?: ""
        if (color !in PupConstants.CHECKIN_COLORS) errors.add(FieldError("color", "Choose green, yellow or red."))
        val moodInt = if (moodRaw == null || moodRaw === JSONObject.NULL || moodRaw == "") 0 else strictInt(moodRaw)
        if (moodInt == null || moodInt < 0 || moodInt > 5) errors.add(FieldError("mood", "Mood must be 1–5."))
        if (needsPresent && needsRaw == null) errors.add(FieldError("needs", "Needs must be a list."))
        val list = needsRaw ?: emptyList()
        if (strict && (list.size > PupConstants.NEEDS.size || list.any { it !is String || it !in PupConstants.NEEDS })) {
            errors.add(FieldError("needs", "Unknown need."))
        }
        val cleanNeeds = PupConstants.NEEDS.filter { n -> list.any { it == n } }.toMutableList()
        if (strict && noteRaw !is String) errors.add(FieldError("note", "Note must be text."))
        if (strict && noteRaw is String && noteRaw.length > PupLimits.CHECKIN_NOTE) errors.add(FieldError("note", "Note is too long."))
        val note = CoreHelpers.cleanText(noteRaw, PupLimits.CHECKIN_NOTE)
        if (strict && privateRaw !is Boolean) errors.add(FieldError("private", "must be true/false"))
        return InputResult(
            errors.isEmpty(),
            errors,
            CheckinInputValue(color, moodInt ?: 0, cleanNeeds, note, privateRaw == true)
        )
    }

    data class AgreementInputValue(
        val kind: String,
        val title: String,
        val details: String,
        val reviewOn: String,
        val points: Int
    )

    fun validateAgreementInput(
        kindRaw: String?,
        titleRaw: Any?,
        detailsRaw: Any?,
        reviewOnRaw: String?,
        pointsRaw: Any?,
        strict: Boolean = false
    ): InputResult<AgreementInputValue> {
        val errors = mutableListOf<FieldError>()
        val kind = kindRaw ?: ""
        if (kind !in PupConstants.AGREEMENT_KINDS) errors.add(FieldError("kind", "Choose what kind of agreement this is."))
        val title = CoreHelpers.cleanText(titleRaw, PupLimits.AGREEMENT_TITLE)
        if (title.isEmpty()) errors.add(FieldError("title", "Give it a short name."))
        if (strict && titleRaw is String && titleRaw.length > PupLimits.AGREEMENT_TITLE) errors.add(FieldError("title", "Too long."))
        if (strict && detailsRaw != null && detailsRaw !== JSONObject.NULL && (detailsRaw !is String || detailsRaw.length > PupLimits.AGREEMENT_DETAILS)) {
            errors.add(FieldError("details", "Too long."))
        }
        val details = CoreHelpers.cleanText(detailsRaw, PupLimits.AGREEMENT_DETAILS)
        val reviewOn = reviewOnRaw?.trim() ?: ""
        if (reviewOn.isNotEmpty() && DateRecurrence.parseDateKey(reviewOn) == null) {
            errors.add(FieldError("reviewOn", "Choose a valid date."))
        }
        val rawPoints = if (pointsRaw == null || pointsRaw === JSONObject.NULL || pointsRaw == "") 0 else strictInt(pointsRaw)
        if (rawPoints == null || rawPoints < 0 || rawPoints > PupLimits.PENALTY_MAX) {
            errors.add(FieldError("points", "Points must be 0–${PupLimits.PENALTY_MAX}."))
        }
        if (kind == "deduction" && rawPoints != null && rawPoints < 1) {
            errors.add(FieldError("points", "Set the most one deduction can take (1–${PupLimits.PENALTY_MAX})."))
        }
        val pts = if ((kind == "consequence" || kind == "deduction" || kind == "selfclick" || kind == "missed") && rawPoints != null) {
            rawPoints.coerceIn(0, PupLimits.PENALTY_MAX)
        } else 0
        return InputResult(errors.isEmpty(), errors, AgreementInputValue(kind, title, details, reviewOn, pts))
    }

    data class RoutineStepInput(val id: String?, val title: String, val points: Int, val proof: ProofSpec?)
    data class RoutineInputValue(
        val title: String,
        val emoji: String,
        val days: MutableList<Int>,
        val by: String,
        val bonus: Int,
        val steps: MutableList<RoutineStep>,
        val active: Boolean
    )

    fun validateRoutineInput(
        titleRaw: Any?,
        emojiRaw: String?,
        daysRaw: List<Any?>?,
        byRaw: String?,
        bonusRaw: Any?,
        stepsRaw: List<RoutineStepInput>?,
        activeRaw: Any?,
        strict: Boolean = false
    ): InputResult<RoutineInputValue> {
        val errors = mutableListOf<FieldError>()
        val title = CoreHelpers.cleanText(titleRaw, PupLimits.ROUTINE_TITLE)
        if (title.isEmpty()) errors.add(FieldError("title", "Give the routine a name."))
        if (strict && (titleRaw !is String || titleRaw.length > PupLimits.ROUTINE_TITLE)) errors.add(FieldError("title", "Name is too long."))
        val emoji = CoreHelpers.cleanText(emojiRaw?.ifEmpty { "🌅" } ?: "🌅", 8).ifEmpty { "🌅" }
        val rawDaysList = daysRaw ?: emptyList()
        val days = rawDaysList.mapNotNull { strictInt(it) }.filter { it in 0..6 }.distinct().sorted().toMutableList()
        if (days.isEmpty() || (strict && days.size != rawDaysList.size)) errors.add(FieldError("days", "Pick at least one day."))
        val by = byRaw ?: ""
        if (DateRecurrence.parseHHMM(by) == null) errors.add(FieldError("by", "Choose the time it's due by."))
        val rawBonus = if (bonusRaw == null || bonusRaw === JSONObject.NULL || bonusRaw == "") 0 else strictInt(bonusRaw)
        if (rawBonus == null || rawBonus < 0 || rawBonus > PupLimits.PRAISE_MAX) {
            errors.add(FieldError("bonus", "Streak bonus must be 0–${PupLimits.PRAISE_MAX}."))
        }
        val bonus = (rawBonus ?: 0).coerceIn(0, PupLimits.PRAISE_MAX)
        val rawSteps = stepsRaw ?: emptyList()
        if (rawSteps.isEmpty()) errors.add(FieldError("steps", "Add at least one step."))
        if (rawSteps.size > PupLimits.ROUTINE_STEPS) errors.add(FieldError("steps", "Up to ${PupLimits.ROUTINE_STEPS} steps."))
        val steps = mutableListOf<RoutineStep>()
        val seen = mutableSetOf<String>()
        rawSteps.take(PupLimits.ROUTINE_STEPS).forEachIndexed { idx, st ->
            val t = CoreHelpers.cleanText(st.title, PupLimits.TITLE)
            if (t.isEmpty()) {
                errors.add(FieldError("steps", "Step ${idx + 1} needs a name."))
                return@forEachIndexed
            }
            var id = if (st.id != null && PupConstants.PART_ID_RE.matches(st.id)) st.id else ""
            if (strict && (id.isEmpty() || id in seen)) errors.add(FieldError("steps", "Invalid step id."))
            while (id.isEmpty() || id in seen) id = CoreHelpers.partId("i")
            seen.add(id)
            if (strict && (st.points < 0 || st.points > PupLimits.POINTS_MAX)) {
                errors.add(FieldError("steps", "Points must be 0–${PupLimits.POINTS_MAX}."))
            }
            val pts = st.points.coerceIn(0, PupLimits.POINTS_MAX)
            steps.add(RoutineStep(id, t, pts, normalizeProof(st.proof)))
        }
        if (strict && activeRaw !is Boolean) errors.add(FieldError("active", "must be true/false"))
        return InputResult(errors.isEmpty(), errors, RoutineInputValue(title, emoji, days, by, bonus, steps, activeRaw != false))
    }

    data class GoalStageInput(
        val id: String?,
        val title: String,
        val points: Int,
        val doneAt: Long = 0L,
        val doneBy: String = "",
        val round: Int = 0
    )

    data class GoalInputValue(
        val title: String,
        val emoji: String,
        val details: String,
        val stages: MutableList<GoalStage>
    )

    fun validateGoalInput(
        titleRaw: Any?,
        emojiRaw: String?,
        detailsRaw: Any?,
        stagesRaw: List<GoalStageInput>?,
        strict: Boolean = false
    ): InputResult<GoalInputValue> {
        val errors = mutableListOf<FieldError>()
        val title = CoreHelpers.cleanText(titleRaw, PupLimits.GOAL_TITLE)
        if (title.isEmpty()) errors.add(FieldError("title", "Give the goal a name."))
        if (strict && (titleRaw !is String || titleRaw.length > PupLimits.GOAL_TITLE)) errors.add(FieldError("title", "Name is too long."))
        val emoji = CoreHelpers.cleanText(emojiRaw?.ifEmpty { "🎯" } ?: "🎯", 8).ifEmpty { "🎯" }
        if (strict && detailsRaw != null && detailsRaw !== JSONObject.NULL && (detailsRaw !is String || detailsRaw.length > PupLimits.GOAL_DETAILS)) {
            errors.add(FieldError("details", "Too long."))
        }
        val details = CoreHelpers.cleanText(detailsRaw, PupLimits.GOAL_DETAILS)
        val rawStages = stagesRaw ?: emptyList()
        if (rawStages.isEmpty()) errors.add(FieldError("stages", "Add at least one stage."))
        if (rawStages.size > PupLimits.GOAL_STAGES) errors.add(FieldError("stages", "Up to ${PupLimits.GOAL_STAGES} stages."))
        val stages = mutableListOf<GoalStage>()
        val seen = mutableSetOf<String>()
        rawStages.take(PupLimits.GOAL_STAGES).forEachIndexed { idx, st ->
            val t = CoreHelpers.cleanText(st.title, PupLimits.TITLE)
            if (t.isEmpty()) {
                errors.add(FieldError("stages", "Stage ${idx + 1} needs a name."))
                return@forEachIndexed
            }
            var id = if (st.id != null && PupConstants.PART_ID_RE.matches(st.id)) st.id else ""
            if (strict && (id.isEmpty() || id in seen)) errors.add(FieldError("stages", "Invalid stage id."))
            while (id.isEmpty() || id in seen) id = CoreHelpers.partId("s")
            seen.add(id)
            if (strict && (st.points < 0 || st.points > PupLimits.POINTS_MAX)) {
                errors.add(FieldError("stages", "Points must be 0–${PupLimits.POINTS_MAX}."))
            }
            val pts = st.points.coerceIn(0, PupLimits.POINTS_MAX)
            val doneAt = if (st.doneAt > 0) st.doneAt else 0L
            val doneBy = if (doneAt > 0 && PupConstants.ID_RE.matches(st.doneBy)) st.doneBy else ""
            val round = st.round.coerceIn(0, 1000)
            if (strict && (st.doneAt != doneAt || (doneAt > 0 && doneBy.isEmpty()))) {
                errors.add(FieldError("stages", "Invalid stage."))
            }
            stages.add(GoalStage(id, t, pts, doneAt, doneBy, round))
        }
        return InputResult(errors.isEmpty(), errors, GoalInputValue(title, emoji, details, stages))
    }

    data class LetterInputValue(val title: String, val body: String, val opensAt: String, val goalId: String)

    fun validateLetterInput(
        titleRaw: Any?,
        bodyRaw: Any?,
        opensAtRaw: String?,
        goalIdRaw: String?,
        strict: Boolean = false
    ): InputResult<LetterInputValue> {
        val errors = mutableListOf<FieldError>()
        val title = CoreHelpers.cleanText(titleRaw, PupLimits.LETTER_TITLE)
        if (strict && (titleRaw !is String || titleRaw.length > PupLimits.LETTER_TITLE)) {
            errors.add(FieldError("title", "Too long."))
        }
        val body = CoreHelpers.cleanText(bodyRaw, PupLimits.LETTER_BODY)
        if (strict) {
            if (bodyRaw !is String || bodyRaw.length > PupLimits.LETTER_BODY) errors.add(FieldError("body", "Write your letter first."))
        } else {
            if (body.isEmpty()) errors.add(FieldError("body", "Write your letter first."))
            else if ((bodyRaw as? String)?.length ?: 0 > PupLimits.LETTER_BODY) errors.add(FieldError("body", "Up to ${PupLimits.LETTER_BODY} characters."))
        }
        val opensAt = opensAtRaw ?: ""
        val goalId = goalIdRaw ?: ""
        if (opensAt.isNotEmpty() && DateRecurrence.parseLocal(opensAt) == null) {
            errors.add(FieldError("opensAt", "Choose a valid date and time."))
        }
        if (goalId.isNotEmpty() && !PupConstants.ID_RE.matches(goalId)) {
            errors.add(FieldError("goalId", "Choose a goal."))
        }
        if (opensAt.isEmpty() && goalId.isEmpty()) {
            errors.add(FieldError("opensAt", "Choose when it can be opened."))
        }
        if (opensAt.isNotEmpty() && goalId.isNotEmpty()) {
            errors.add(FieldError("opensAt", "Choose a date or a goal, not both."))
        }
        return InputResult(errors.isEmpty(), errors, LetterInputValue(title, body, opensAt, goalId))
    }

    // ---- JSON primitive helpers ----

    fun strictInt(v: Any?): Int? = when (v) {
        is Int -> v
        is Long -> if (v in Int.MIN_VALUE..Int.MAX_VALUE) v.toInt() else null
        is Double -> if (v.isFinite() && v % 1.0 == 0.0 && v >= Int.MIN_VALUE && v <= Int.MAX_VALUE) v.toInt() else null
        is Float -> if (v.isFinite() && v % 1f == 0f && v >= Int.MIN_VALUE && v <= Int.MAX_VALUE) v.toInt() else null
        else -> null
    }

    fun strictLong(v: Any?): Long? = when (v) {
        is Long -> if (v >= 0) v else null
        is Int -> if (v >= 0) v.toLong() else null
        is Double -> if (v.isFinite() && v >= 0.0 && v <= Long.MAX_VALUE) v.toLong() else null
        is Float -> if (v.isFinite() && v >= 0f && v <= Long.MAX_VALUE) v.toLong() else null
        else -> null
    }

    fun asNumber(v: Any?): Number? = when (v) {
        is Number -> v
        is String -> v.trim().toDoubleOrNull()
        else -> null
    }

    fun <T> trimNewest(list: List<T>, max: Int, atOf: (T) -> Long, idOf: (T) -> String): MutableList<T> {
        val sorted = list.sortedWith { a, b ->
            val cmp = atOf(a).compareTo(atOf(b))
            if (cmp != 0) cmp else idOf(a).compareTo(idOf(b))
        }
        return if (sorted.size > max) sorted.subList(sorted.size - max, sorted.size).toMutableList()
        else sorted.toMutableList()
    }
}
