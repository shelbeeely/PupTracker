package com.puptracker.app.core

import androidx.compose.runtime.Immutable

object PupConstants {
    const val SCHEMA_VERSION = 2
    const val BACKUP_FORMAT = "pup-tracker-backup-v2"
    const val LEGACY_BACKUP_FORMAT = "pup-tracker-backup-v1"
    const val SYNC_FORMAT = "pup-tracker-sync-v6"
    const val BOOK_FORMAT = "pup-book-v1"
    const val BOOK_BACKUP_FORMAT = "pup-tracker-book-backup-v1"
    const val MAX_PARTNERS = 8
    val OLD_SYNC_FORMATS = setOf(
        "pup-tracker-sync-v1",
        "pup-tracker-sync-v2",
        "pup-tracker-sync-v3",
        "pup-tracker-sync-v4",
        "pup-tracker-sync-v5"
    )

    const val MONTH_MS = 30L * 86_400_000L
    const val DAY_MS = 86_400_000L
    const val HOUR_MS = 3_600_000L
    const val PROOF_KEEP_MS = 30L * 86_400_000L
    const val MISS_GRACE_MS = 60_000L

    val REVIEW_MONTHS = listOf(0, 1, 3, 6)
    val STREAK_BONUS = listOf(7 to 1, 30 to 3, 100 to 10)
    val COUNTDOWN = listOf(60, 30, 10, 0)

    val REPEAT_FREQS = listOf("none", "daily", "weekdays", "weekly", "monthly")
    val LEDGER_TYPES = listOf("complete", "reopen", "redeem", "adjust", "miss", "excuse", "forgive")
    val PROOF_STATUS = listOf("pending", "approved", "returned", "withdrawn")
    val ROLES = listOf("solo", "organizer", "participant")
    val SOUNDS = listOf("off", "clicker", "chime", "pop")
    val PRIVACY = listOf("generic", "detailed")
    val THEMES = listOf("berry", "lilac", "mint", "honey")
    val COLLARS = listOf("pink", "purple", "mint", "gold", "blue", "red", "black", "silver")

    val AVATARS = listOf("🐶", "🐕", "🐩", "🦮", "🐾", "🐺", "🦊", "🐱", "🐰", "🦝", "🐼")
    val OWNER_AVATARS = listOf("👑", "🦁", "🐯", "🐆", "🦅", "🐉", "🦉", "🐻", "🗝️", "🎩", "🌙", "🔥", "💎", "⚜️")
    val ALL_AVATARS = AVATARS + OWNER_AVATARS

    val AVATAR_FRAMES = listOf("auto", "collar", "ring", "plain")
    val AVATAR_BADGES = listOf("", "👑", "🗝️", "⭐", "💜", "🔒", "🐾", "🔥", "🌙", "🎀", "🦴")
    val LEAD_TIMES = listOf(0, 5, 10, 15, 30, 60, 120, 1440)

    val ACTIVITY_KEEP: Map<String, Long> = linkedMapOf(
        "6h" to 6 * HOUR_MS,
        "12h" to 12 * HOUR_MS,
        "1d" to 24 * HOUR_MS,
        "3d" to 72 * HOUR_MS,
        "1w" to 168 * HOUR_MS,
        "1m" to 720 * HOUR_MS,
        "forever" to Long.MAX_VALUE,
        "off" to 0L
    )

    val CHECKIN_COLORS = listOf("green", "yellow", "red")
    val NEEDS = listOf("attention", "reassurance", "space", "rest", "structure", "play", "aftercare", "talk")
    val NOTE_EMOJI = listOf("💖", "🐾", "🦴", "⭐", "🌟", "🎀", "🏅", "🤗", "😊", "🌈")
    val REWARD_EMOJI = listOf("🎁", "🦴", "🎀", "🐾", "🍦", "🍪", "🎬", "🎮", "🛁", "🌙", "🍕", "☕", "🌳", "🎵", "📚", "🧸")
    val ROUTINE_EMOJI = listOf("🌅", "🌙", "☀️", "🧹", "💪", "🧘", "🛁", "📚", "🐾", "⭐", "💧", "🦴")
    val GOAL_EMOJI = listOf("🎯", "🦮", "🐾", "🏅", "🎓", "💪", "🧠", "⭐", "🦴", "🌱", "🎀", "🔔")

    val AGREEMENT_KINDS = listOf("rule", "consequence", "deduction", "selfclick", "missed", "limit", "soft-limit", "aftercare")
    val SHARED_KINDS = listOf("rule", "consequence", "deduction", "selfclick", "missed")
    val REQUEST_KINDS = listOf("reward", "permission", "task", "attention")
    val REQUEST_STATUS = listOf("pending", "approved", "declined", "withdrawn")
    val CONSEQUENCE_STATUS = listOf("pending", "accepted", "declined", "done", "cancelled")

    val ROLE_NAMES: Map<String, Pair<String, String>> = linkedMapOf(
        "organizer" to ("Organizer" to "Participant"),
        "handler" to ("Handler" to "Pup"),
        "dom" to ("Dom" to "sub"),
        "owner" to ("Owner" to "Pet"),
        "trainer" to ("Trainer" to "Pup")
    )

    val ID_RE = Regex("^[A-Za-z0-9_-]{1,64}$")
    val PHOTO_ID_RE = Regex("^ph-[A-Za-z0-9_-]{8,40}$")
    val AUDIO_ID_RE = Regex("^au-[A-Za-z0-9_-]{8,40}$")
    val PART_ID_RE = Regex("^[a-z][0-9a-f]{6}$")
    val PHOTO_RE = Regex("^data:image/(jpeg|png|webp);base64,[A-Za-z0-9+/]+={0,2}$")
    val LOCAL_RE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2})$")
    val DATE_RE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
    val HHMM_RE = Regex("^([01]\\d|2[0-3]):([0-5]\\d)$")
}

object PupLimits {
    const val TITLE = 70
    const val NOTE = 180
    const val NAME = 32
    const val POINTS_MAX = 100
    const val REWARD_TITLE = 40
    const val REWARD_DESCRIPTION = 120
    const val REWARD_COST_MAX = 1000
    const val TASKS = 5000
    const val LEDGER = 50000
    const val REWARDS = 200
    const val ACTIVITY = 500
    const val REMINDERS = 200
    const val INTERVAL = 99
    const val ID_LENGTH = 64
    const val CHECKIN_NOTE = 200
    const val CHECKINS = 1000
    const val NOTE_TEXT = 200
    const val NOTES = 500
    const val PRAISE_MAX = 50
    const val AGREEMENT_TITLE = 70
    const val AGREEMENT_DETAILS = 400
    const val AGREEMENTS = 200
    const val PENALTY_MAX = 50
    const val CONSEQUENCE_REASON = 200
    const val CONSEQUENCES = 500
    const val OPEN_CONSEQUENCES = 3
    const val REQUEST_TEXT = 200
    const val REQUESTS = 500
    const val OPEN_REQUESTS = 10
    const val DEDUCTIONS_PER_DAY = 3
    const val PHOTO = 60000
    const val CLICKS = 20
    const val ALERTS = 40
    const val ALERT_TEXT = 160
    const val PROOF_PHOTOS_MAX = 5
    const val PROOF_NOTE = 200
    const val SUBMISSIONS = 1000
    const val ROUTINE_TITLE = 40
    const val ROUTINES = 30
    const val ROUTINE_STEPS = 10
    const val GOAL_TITLE = 70
    const val GOAL_DETAILS = 400
    const val GOALS = 100
    const val GOAL_STAGES = 12
    const val LETTER_TITLE = 60
    const val LETTER_BODY = 1000
    const val LETTERS = 200
    const val SEALED_LETTERS = 50
}

@Immutable
data class RepeatRule(
    val freq: String = "none",
    val interval: Int = 1,
    val days: List<Int> = emptyList(),
    val until: String = "",
    val start: String = ""
)

@Immutable
data class ProofSpec(
    val photos: Int = 0,
    val voice: Boolean = false
)

@Immutable
data class AvatarLook(
    val emoji: String,
    val photo: String,
    val color: String,
    val frame: String,
    val badge: String
)

data class Profile(
    var name: String = "Pup",
    var role: String = "solo",
    var avatar: String = "🐶",
    var collar: String = "pink",
    var theme: String = "berry",
    var frame: String = "auto",
    var badge: String = "",
    var photo: String = ""
) {
    fun deepCopy() = copy()
}

data class Settings(
    var sound: String = "clicker",
    var volume: Double = 0.5,
    var notifications: Boolean = true,
    var leadMinutes: Int = 15,
    var countdown: Boolean = true,
    var quietEnabled: Boolean = false,
    var quietStart: String = "22:00",
    var quietEnd: String = "07:00",
    var notificationPrivacy: String = "generic",
    var paused: Boolean = false,
    var pausedAt: Long = 0L,
    var roleNames: String = "organizer",
    var checkinReminder: Boolean = false,
    var checkinTime: String = "20:00",
    var live: Boolean = false,
    var bgCheck: Boolean = true,
    var activityKeep: String = "forever",
    var notesKeep: String = "forever",
    var widgetNames: Boolean = true
) {
    fun deepCopy() = copy()
}

data class Member(
    var name: String = "Pup",
    var role: String = "solo",
    var avatar: String = "🐶",
    var paused: Boolean = false,
    var updatedAt: Long = 0L,
    var collar: String = "pink",
    var frame: String = "auto",
    var badge: String = "",
    var photo: String = ""
) {
    fun deepCopy() = copy()
}

data class RoleLock(
    val owner: String,
    val pup: String,
    val at: Long
)

data class PartnerInfo(
    var deviceId: String,
    var name: String,
    var role: String,
    var pairedAt: Long = 0L,
    var lock: RoleLock? = null
) {
    fun deepCopy() = copy(lock = lock?.copy())
}

data class PupTask(
    val id: String,
    var title: String,
    var due: String,
    var points: Int,
    var note: String,
    var repeat: RepeatRule,
    var proof: ProofSpec? = null,
    var assignee: String? = null,
    var routineId: String? = null,
    var seriesId: String,
    var createdAt: Long,
    var updatedAt: Long,
    var updatedBy: String,
    var deleted: Boolean = false
) {
    fun deepCopy() = copy(repeat = repeat.copy(days = repeat.days.toList()))
}

data class LedgerEntry(
    val id: String,
    val type: String,
    val taskId: String? = null,
    val rewardId: String? = null,
    val title: String = "",
    val points: Int = 0,
    val at: Long = 0L,
    val by: String = "",
    var `for`: String? = null,
    val due: String? = null
) {
    fun deepCopy() = copy()
}

data class PupReward(
    val id: String,
    var title: String,
    var emoji: String = "🎁",
    var cost: Int = 10,
    var description: String = "",
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy()
}

data class ActivityEntry(
    val id: String,
    val at: Long,
    val by: String,
    val type: String,
    val ref: String = "",
    val text: String = ""
) {
    fun deepCopy() = copy()
}

data class Checkin(
    val id: String,
    val at: Long,
    val by: String,
    var color: String,
    var mood: Int = 0,
    var needs: MutableList<String> = mutableListOf(),
    var note: String = "",
    var `private`: Boolean = false,
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy(needs = needs.toMutableList())
}

data class KindNote(
    val id: String,
    val at: Long,
    val by: String,
    val to: String = "",
    var text: String = "",
    var emoji: String = "💖",
    var points: Int = 0,
    var clicks: Int = 0,
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy()
}

data class Consent(
    val v: Long,
    val yes: Boolean,
    val at: Long
) {
    fun deepCopy() = copy()
}

data class Agreement(
    val id: String,
    var kind: String,
    var title: String,
    var details: String = "",
    var reviewOn: String = "",
    var points: Int = 0,
    val createdAt: Long = 0L,
    val createdBy: String = "",
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false,
    var consents: MutableMap<String, Consent> = mutableMapOf(),
    var reviews: MutableMap<String, Long> = mutableMapOf()
) {
    fun deepCopy() = copy(
        consents = consents.mapValues { it.value.deepCopy() }.toMutableMap(),
        reviews = reviews.toMutableMap()
    )
}

data class ReviewPlan(
    var months: Int = 3,
    var updatedAt: Long = 0L,
    var updatedBy: String = ""
) {
    fun deepCopy() = copy()
}

data class Consequence(
    val id: String,
    val at: Long,
    val by: String,
    val to: String,
    val agreementId: String,
    var title: String,
    var details: String = "",
    var points: Int = 0,
    var reason: String = "",
    var status: String = "pending",
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy()
}

data class PupRequest(
    val id: String,
    val at: Long,
    val by: String,
    val to: String,
    val kind: String,
    val text: String = "",
    val rewardId: String = "",
    val title: String = "",
    val cost: Int = 0,
    var status: String = "pending",
    var reply: String = "",
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy()
}

data class ProofSubmission(
    val id: String,
    val taskId: String,
    val title: String,
    val at: Long,
    val by: String,
    val photos: MutableList<String> = mutableListOf(),
    val audio: String = "",
    val note: String = "",
    var status: String = "pending",
    var reply: String = "",
    var reviewedAt: Long = 0L,
    var reviewedBy: String = "",
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy(photos = photos.toMutableList())
}

data class RoutineStep(
    val id: String,
    var title: String,
    var points: Int = 5,
    var proof: ProofSpec? = null
) {
    fun deepCopy() = copy()
}

data class Routine(
    val id: String,
    var title: String,
    var emoji: String = "🌅",
    var days: MutableList<Int> = mutableListOf(),
    var by: String = "09:00",
    var bonus: Int = 0,
    var steps: MutableList<RoutineStep> = mutableListOf(),
    var active: Boolean = true,
    var start: String = "",
    val createdAt: Long = 0L,
    val createdBy: String = "",
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy(
        days = days.toMutableList(),
        steps = steps.map { it.deepCopy() }.toMutableList()
    )
}

data class GoalStage(
    val id: String,
    var title: String,
    var points: Int = 0,
    var doneAt: Long = 0L,
    var doneBy: String = "",
    var round: Int = 0
) {
    fun deepCopy() = copy()
}

data class TrainingGoal(
    val id: String,
    var title: String,
    var emoji: String = "🎯",
    var details: String = "",
    var stages: MutableList<GoalStage> = mutableListOf(),
    val createdAt: Long = 0L,
    val createdBy: String = "",
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy(stages = stages.map { it.deepCopy() }.toMutableList())
}

data class SealedLetter(
    val id: String,
    val at: Long,
    val by: String,
    val to: String,
    var title: String = "",
    var body: String = "",
    var opensAt: String = "",
    var goalId: String = "",
    var openedAt: Long = 0L,
    var updatedAt: Long = 0L,
    var updatedBy: String = "",
    var deleted: Boolean = false
) {
    fun deepCopy() = copy()
}

data class PupState(
    var schemaVersion: Int = PupConstants.SCHEMA_VERSION,
    var deviceId: String,
    var profile: Profile = Profile(),
    var settings: Settings = Settings(),
    var tasks: MutableList<PupTask> = mutableListOf(),
    var ledger: MutableList<LedgerEntry> = mutableListOf(),
    var rewards: MutableList<PupReward> = mutableListOf(),
    var activity: MutableList<ActivityEntry> = mutableListOf(),
    var checkins: MutableList<Checkin> = mutableListOf(),
    var notes: MutableList<KindNote> = mutableListOf(),
    var hiddenNotes: MutableList<String> = mutableListOf(),
    var agreements: MutableList<Agreement> = mutableListOf(),
    var consequences: MutableList<Consequence> = mutableListOf(),
    var requests: MutableList<PupRequest> = mutableListOf(),
    var submissions: MutableList<ProofSubmission> = mutableListOf(),
    var routines: MutableList<Routine> = mutableListOf(),
    var goals: MutableList<TrainingGoal> = mutableListOf(),
    var letters: MutableList<SealedLetter> = mutableListOf(),
    var reviewPlan: ReviewPlan = ReviewPlan(),
    var members: MutableMap<String, Member> = mutableMapOf(),
    var partner: PartnerInfo? = null
) {
    fun deepCopy(): PupState = PupState(
        schemaVersion = schemaVersion,
        deviceId = deviceId,
        profile = profile.deepCopy(),
        settings = settings.deepCopy(),
        tasks = tasks.map { it.deepCopy() }.toMutableList(),
        ledger = ledger.map { it.deepCopy() }.toMutableList(),
        rewards = rewards.map { it.deepCopy() }.toMutableList(),
        activity = activity.map { it.deepCopy() }.toMutableList(),
        checkins = checkins.map { it.deepCopy() }.toMutableList(),
        notes = notes.map { it.deepCopy() }.toMutableList(),
        hiddenNotes = hiddenNotes.toMutableList(),
        agreements = agreements.map { it.deepCopy() }.toMutableList(),
        consequences = consequences.map { it.deepCopy() }.toMutableList(),
        requests = requests.map { it.deepCopy() }.toMutableList(),
        submissions = submissions.map { it.deepCopy() }.toMutableList(),
        routines = routines.map { it.deepCopy() }.toMutableList(),
        goals = goals.map { it.deepCopy() }.toMutableList(),
        letters = letters.map { it.deepCopy() }.toMutableList(),
        reviewPlan = reviewPlan.deepCopy(),
        members = members.mapValues { it.value.deepCopy() }.toMutableMap(),
        partner = partner?.deepCopy()
    )
}

data class PupBook(
    val format: String = PupConstants.BOOK_FORMAT,
    val deviceId: String,
    val order: MutableList<String> = mutableListOf(),
    val rels: MutableMap<String, PupState> = mutableMapOf(),
    var solo: PupState? = null
) {
    fun deepCopy(): PupBook = PupBook(
        format = format,
        deviceId = deviceId,
        order = order.toMutableList(),
        rels = rels.mapValues { it.value.deepCopy() }.toMutableMap(),
        solo = solo?.deepCopy()
    )
}

data class PupContext(val now: Long, val by: String, val proofOk: Boolean = false, val earner: String? = null)

data class FieldError(val field: String, val message: String)

data class RoleSummary(val mode: String, val owner: String?, val pup: String?)

data class FoldedLedger(
    val done: Map<String, LedgerEntry>,
    val failed: Map<String, LedgerEntry>,
    val handled: Set<String>,
    val effective: List<LedgerEntry>,
    val earned: Int,
    val spent: Int,
    val balance: Int,
    val redemptions: Int
)

data class DayCount(val key: String, val epochDay: Long, val count: Int, val points: Int)
data class StreakSummary(val current: Int, val best: Int)
data class TodayProgress(val due: Int, val done: Int)
data class WindowProgress(val days: List<DayCount> = emptyList(), val count: Int = 0, val points: Int = 0)

data class ProgressSummary(
    val balance: Int,
    val earned: Int,
    val spent: Int,
    val completedTotal: Int,
    val open: Int,
    val today: TodayProgress,
    val week: WindowProgress,
    val lastWeek: WindowProgress,
    val month: WindowProgress,
    val streak: StreakSummary,
    val redemptions: Int
)

@Immutable
data class BadgeItem(
    val id: String,
    val emoji: String,
    val name: String,
    val hint: String,
    val earned: Boolean,
    val goal: Boolean = false
)

data class VisibleTasksResult(
    val open: List<PupTask>,
    val done: List<PupTask>,
    val missed: List<PupTask>,
    val folded: FoldedLedger
)

data class AgreementStatus(
    val active: Boolean,
    val agreed: List<String>,
    val withdrawn: List<String>,
    val waiting: List<String>,
    val needsReview: Boolean
)

data class RoutineStreak(
    val current: Int,
    val best: Int,
    val runStart: String,
    val todayTotal: Int,
    val todayDone: Int,
    val lastBy: String
)

data class RoutineBoardEntry(
    val routine: Routine,
    val today: Boolean,
    val steps: List<PupTask>,
    val done: Int,
    val streak: RoutineStreak,
    val folded: FoldedLedger
)

data class ReminderSpec(
    val id: String,
    val task: String = "",
    val kind: String = "",
    val proof: Boolean = false,
    val at: Long,
    val title: String,
    val text: String
)

data class PartnerAlertPayload(
    val id: String,
    val at: Long,
    val kind: String,
    val title: String,
    val text: String
)

data class CheckinDayDot(val key: String, val epochDay: Long, val color: String?, val count: Int)
