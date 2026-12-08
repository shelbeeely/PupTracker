package com.puptracker.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

data class LoadBookResult(val book: PupBook?, val source: String, val errors: List<String> = emptyList())
data class LoadStateResult(val state: PupState?, val source: String, val errors: List<String> = emptyList())

object JsonCodec {

    private fun isoUtc(ms: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(ms))
    }

    // ---- To JSON ----

    fun repeatToJson(r: RepeatRule): JSONObject = JSONObject().apply {
        put("freq", r.freq)
        put("interval", r.interval)
        put("days", JSONArray().apply { r.days.forEach { put(it) } })
        put("until", r.until)
        put("start", r.start)
    }

    fun proofToJson(p: ProofSpec?): Any = if (p == null) JSONObject.NULL else JSONObject().apply {
        put("photos", p.photos)
        put("voice", p.voice)
    }

    fun taskToJson(t: PupTask): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("title", t.title)
        put("due", t.due)
        put("points", t.points)
        put("note", t.note)
        put("repeat", repeatToJson(t.repeat))
        put("proof", proofToJson(t.proof))
        t.assignee?.let { put("assignee", it) }
        t.routineId?.let { put("routineId", it) }
        put("seriesId", t.seriesId)
        put("createdAt", t.createdAt)
        put("updatedAt", t.updatedAt)
        put("updatedBy", t.updatedBy)
        put("deleted", t.deleted)
    }

    fun ledgerToJson(e: LedgerEntry): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("type", e.type)
        e.taskId?.let { put("taskId", it) }
        e.rewardId?.let { put("rewardId", it) }
        put("title", e.title)
        put("points", e.points)
        put("at", e.at)
        put("by", e.by)
        e.`for`?.let { put("for", it) }
        e.due?.let { put("due", it) }
    }

    fun rewardToJson(r: PupReward): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("title", r.title)
        put("emoji", r.emoji)
        put("cost", r.cost)
        put("description", r.description)
        put("updatedAt", r.updatedAt)
        put("updatedBy", r.updatedBy)
        put("deleted", r.deleted)
    }

    fun activityToJson(a: ActivityEntry): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("at", a.at)
        put("by", a.by)
        put("type", a.type)
        put("ref", a.ref)
        put("text", a.text)
    }

    fun checkinToJson(c: Checkin): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("at", c.at)
        put("by", c.by)
        put("color", c.color)
        put("mood", c.mood)
        put("needs", JSONArray().apply { c.needs.forEach { put(it) } })
        put("note", c.note)
        put("private", c.`private`)
        put("updatedAt", c.updatedAt)
        put("updatedBy", c.updatedBy)
        put("deleted", c.deleted)
    }

    fun noteToJson(n: KindNote): JSONObject = JSONObject().apply {
        put("id", n.id)
        put("at", n.at)
        put("by", n.by)
        put("to", n.to)
        put("text", n.text)
        put("emoji", n.emoji)
        put("points", n.points)
        if (n.clicks > 0) put("clicks", n.clicks)
        put("updatedAt", n.updatedAt)
        put("updatedBy", n.updatedBy)
        put("deleted", n.deleted)
    }

    fun agreementToJson(a: Agreement): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("kind", a.kind)
        put("title", a.title)
        put("details", a.details)
        put("reviewOn", a.reviewOn)
        put("points", a.points)
        put("createdAt", a.createdAt)
        put("createdBy", a.createdBy)
        put("updatedAt", a.updatedAt)
        put("updatedBy", a.updatedBy)
        put("deleted", a.deleted)
        put("consents", JSONObject().apply {
            for ((k, c) in a.consents) {
                put(k, JSONObject().apply {
                    put("v", c.v)
                    put("yes", c.yes)
                    put("at", c.at)
                })
            }
        })
        if (a.reviews.isNotEmpty()) {
            put("reviews", JSONObject().apply {
                for ((k, v) in a.reviews) put(k, v)
            })
        }
    }

    fun consequenceToJson(q: Consequence): JSONObject = JSONObject().apply {
        put("id", q.id)
        put("at", q.at)
        put("by", q.by)
        put("to", q.to)
        put("agreementId", q.agreementId)
        put("title", q.title)
        put("details", q.details)
        put("points", q.points)
        put("reason", q.reason)
        put("status", q.status)
        put("updatedAt", q.updatedAt)
        put("updatedBy", q.updatedBy)
        put("deleted", q.deleted)
    }

    fun requestToJson(q: PupRequest): JSONObject = JSONObject().apply {
        put("id", q.id)
        put("at", q.at)
        put("by", q.by)
        put("to", q.to)
        put("kind", q.kind)
        put("text", q.text)
        put("rewardId", q.rewardId)
        put("title", q.title)
        put("cost", q.cost)
        put("status", q.status)
        put("reply", q.reply)
        put("updatedAt", q.updatedAt)
        put("updatedBy", q.updatedBy)
        put("deleted", q.deleted)
    }

    fun submissionToJson(s: ProofSubmission): JSONObject = JSONObject().apply {
        put("id", s.id)
        put("taskId", s.taskId)
        put("title", s.title)
        put("at", s.at)
        put("by", s.by)
        put("photos", JSONArray().apply { s.photos.forEach { put(it) } })
        put("audio", s.audio)
        put("note", s.note)
        put("status", s.status)
        put("reply", s.reply)
        put("reviewedAt", s.reviewedAt)
        put("reviewedBy", s.reviewedBy)
        put("updatedAt", s.updatedAt)
        put("updatedBy", s.updatedBy)
        put("deleted", s.deleted)
    }

    fun routineToJson(r: Routine): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("title", r.title)
        put("emoji", r.emoji)
        put("days", JSONArray().apply { r.days.forEach { put(it) } })
        put("by", r.by)
        put("bonus", r.bonus)
        put("steps", JSONArray().apply {
            r.steps.forEach { st ->
                put(JSONObject().apply {
                    put("id", st.id)
                    put("title", st.title)
                    put("points", st.points)
                    put("proof", proofToJson(st.proof))
                })
            }
        })
        put("active", r.active)
        put("start", r.start)
        put("createdAt", r.createdAt)
        put("createdBy", r.createdBy)
        put("updatedAt", r.updatedAt)
        put("updatedBy", r.updatedBy)
        put("deleted", r.deleted)
    }

    fun goalToJson(g: TrainingGoal): JSONObject = JSONObject().apply {
        put("id", g.id)
        put("title", g.title)
        put("emoji", g.emoji)
        put("details", g.details)
        put("stages", JSONArray().apply {
            g.stages.forEach { st ->
                put(JSONObject().apply {
                    put("id", st.id)
                    put("title", st.title)
                    put("points", st.points)
                    put("doneAt", st.doneAt)
                    put("doneBy", st.doneBy)
                    put("round", st.round)
                })
            }
        })
        put("createdAt", g.createdAt)
        put("createdBy", g.createdBy)
        put("updatedAt", g.updatedAt)
        put("updatedBy", g.updatedBy)
        put("deleted", g.deleted)
    }

    fun letterToJson(l: SealedLetter): JSONObject = JSONObject().apply {
        put("id", l.id)
        put("at", l.at)
        put("by", l.by)
        put("to", l.to)
        put("title", l.title)
        put("body", l.body)
        put("opensAt", l.opensAt)
        put("goalId", l.goalId)
        put("openedAt", l.openedAt)
        put("updatedAt", l.updatedAt)
        put("updatedBy", l.updatedBy)
        put("deleted", l.deleted)
    }

    fun profileToJson(p: Profile): JSONObject = JSONObject().apply {
        put("name", p.name)
        put("role", p.role)
        put("avatar", p.avatar)
        put("collar", p.collar)
        put("theme", p.theme)
        put("frame", p.frame)
        put("badge", p.badge)
        put("photo", p.photo)
    }

    fun settingsToJson(s: Settings): JSONObject = JSONObject().apply {
        put("sound", s.sound)
        put("volume", s.volume)
        put("notifications", s.notifications)
        put("leadMinutes", s.leadMinutes)
        put("countdown", s.countdown)
        put("quietEnabled", s.quietEnabled)
        put("quietStart", s.quietStart)
        put("quietEnd", s.quietEnd)
        put("notificationPrivacy", s.notificationPrivacy)
        put("paused", s.paused)
        put("pausedAt", s.pausedAt)
        put("roleNames", s.roleNames)
        put("checkinReminder", s.checkinReminder)
        put("checkinTime", s.checkinTime)
        put("live", s.live)
        put("bgCheck", s.bgCheck)
        put("activityKeep", s.activityKeep)
        put("notesKeep", s.notesKeep)
        put("widgetNames", s.widgetNames)
    }

    fun reviewPlanToJson(p: ReviewPlan): JSONObject = JSONObject().apply {
        put("months", p.months)
        put("updatedAt", p.updatedAt)
        put("updatedBy", p.updatedBy)
    }

    fun memberToJson(m: Member): JSONObject = JSONObject().apply {
        put("name", m.name)
        put("role", m.role)
        put("avatar", m.avatar)
        put("paused", m.paused)
        put("updatedAt", m.updatedAt)
        put("collar", m.collar)
        put("frame", m.frame)
        put("badge", m.badge)
        put("photo", m.photo)
    }

    fun partnerToJson(p: PartnerInfo?): Any = if (p == null) JSONObject.NULL else JSONObject().apply {
        put("deviceId", p.deviceId)
        put("name", p.name)
        put("role", p.role)
        put("pairedAt", p.pairedAt)
        p.lock?.let { l ->
            put("lock", JSONObject().apply {
                put("owner", l.owner)
                put("pup", l.pup)
                put("at", l.at)
            })
        }
    }

    fun stateToJson(s: PupState): JSONObject = JSONObject().apply {
        put("schemaVersion", s.schemaVersion)
        put("deviceId", s.deviceId)
        put("profile", profileToJson(s.profile))
        put("settings", settingsToJson(s.settings))
        put("tasks", JSONArray().apply { s.tasks.forEach { put(taskToJson(it)) } })
        put("ledger", JSONArray().apply { s.ledger.forEach { put(ledgerToJson(it)) } })
        put("rewards", JSONArray().apply { s.rewards.forEach { put(rewardToJson(it)) } })
        put("activity", JSONArray().apply { s.activity.forEach { put(activityToJson(it)) } })
        put("checkins", JSONArray().apply { s.checkins.forEach { put(checkinToJson(it)) } })
        put("notes", JSONArray().apply { s.notes.forEach { put(noteToJson(it)) } })
        put("hiddenNotes", JSONArray().apply { s.hiddenNotes.forEach { put(it) } })
        put("agreements", JSONArray().apply { s.agreements.forEach { put(agreementToJson(it)) } })
        put("consequences", JSONArray().apply { s.consequences.forEach { put(consequenceToJson(it)) } })
        put("requests", JSONArray().apply { s.requests.forEach { put(requestToJson(it)) } })
        put("submissions", JSONArray().apply { s.submissions.forEach { put(submissionToJson(it)) } })
        put("routines", JSONArray().apply { s.routines.forEach { put(routineToJson(it)) } })
        put("goals", JSONArray().apply { s.goals.forEach { put(goalToJson(it)) } })
        put("letters", JSONArray().apply { s.letters.forEach { put(letterToJson(it)) } })
        put("reviewPlan", reviewPlanToJson(s.reviewPlan))
        put("members", JSONObject().apply { for ((k, v) in s.members) put(k, memberToJson(v)) })
        put("partner", partnerToJson(s.partner))
    }

    fun serializeState(state: PupState): String = stateToJson(state).toString()

    fun bookToJson(book: PupBook): JSONObject = JSONObject().apply {
        put("format", book.format)
        put("deviceId", book.deviceId)
        put("order", JSONArray().apply { book.order.forEach { put(it) } })
        put("rels", JSONObject().apply {
            for ((k, v) in book.rels) put(k, stateToJson(v))
        })
        put("solo", book.solo?.let { stateToJson(it) } ?: JSONObject.NULL)
    }

    fun serializeBook(book: PupBook): String = bookToJson(book).toString()

    fun serializeBackup(state: PupState, now: Long): JSONObject = JSONObject().apply {
        put("format", PupConstants.BACKUP_FORMAT)
        put("schemaVersion", PupConstants.SCHEMA_VERSION)
        put("exportedAt", isoUtc(now))
        put("data", JSONObject().apply {
            put("profile", profileToJson(state.profile))
            put("settings", settingsToJson(state.settings))
            put("tasks", JSONArray().apply { state.tasks.forEach { put(taskToJson(it)) } })
            put("ledger", JSONArray().apply { state.ledger.forEach { put(ledgerToJson(it)) } })
            put("rewards", JSONArray().apply { state.rewards.forEach { put(rewardToJson(it)) } })
            put("activity", JSONArray().apply { state.activity.forEach { put(activityToJson(it)) } })
            put("checkins", JSONArray().apply { state.checkins.forEach { put(checkinToJson(it)) } })
            put("notes", JSONArray().apply { state.notes.forEach { put(noteToJson(it)) } })
            put("agreements", JSONArray().apply { state.agreements.forEach { put(agreementToJson(it)) } })
            put("consequences", JSONArray().apply { state.consequences.forEach { put(consequenceToJson(it)) } })
            put("requests", JSONArray().apply { state.requests.forEach { put(requestToJson(it)) } })
            put("submissions", JSONArray().apply { state.submissions.forEach { put(submissionToJson(it)) } })
            put("routines", JSONArray().apply { state.routines.forEach { put(routineToJson(it)) } })
            put("goals", JSONArray().apply { state.goals.forEach { put(goalToJson(it)) } })
            put("letters", JSONArray().apply { state.letters.forEach { put(letterToJson(it)) } })
            put("reviewPlan", reviewPlanToJson(state.reviewPlan))
        })
    }

    fun serializeBookBackup(book: PupBook, now: Long): JSONObject = JSONObject().apply {
        put("format", PupConstants.BOOK_BACKUP_FORMAT)
        put("exportedAt", isoUtc(now))
        put("order", JSONArray().apply { book.order.forEach { put(it) } })
        put("rels", JSONObject().apply {
            for (id in book.order) {
                book.rels[id]?.let { put(id, serializeBackup(it, now)) }
            }
        })
        put("solo", book.solo?.let { serializeBackup(it, now) } ?: JSONObject.NULL)
    }

    fun syncPayloadJson(state: PupState, now: Long): JSONObject {
        PupCore.touchMember(state, now)
        val partnerId = state.partner?.deviceId ?: ""
        val alerts = SyncMerge.alertsFor(state, partnerId, now)
        return JSONObject().apply {
            put("format", PupConstants.SYNC_FORMAT)
            put("schemaVersion", PupConstants.SCHEMA_VERSION)
            put("from", state.deviceId)
            put("sentAt", now)
            put("alerts", JSONArray().apply {
                alerts.forEach { al ->
                    put(JSONObject().apply {
                        put("id", al.id)
                        put("at", al.at)
                        put("kind", al.kind)
                        put("title", al.title)
                        put("text", al.text)
                    })
                }
            })
            put("data", JSONObject().apply {
                put("tasks", JSONArray().apply { state.tasks.forEach { put(taskToJson(it)) } })
                put("ledger", JSONArray().apply { state.ledger.forEach { put(ledgerToJson(it)) } })
                put("rewards", JSONArray().apply { state.rewards.forEach { put(rewardToJson(it)) } })
                put("activity", JSONArray().apply { state.activity.forEach { put(activityToJson(it)) } })
                put("members", JSONObject().apply { for ((k, v) in state.members) put(k, memberToJson(v)) })
                put("checkins", JSONArray().apply { state.checkins.filter { !it.`private` }.forEach { put(checkinToJson(it)) } })
                put("notes", JSONArray().apply { state.notes.forEach { put(noteToJson(it)) } })
                put("agreements", JSONArray().apply { state.agreements.forEach { put(agreementToJson(it)) } })
                put("consequences", JSONArray().apply { state.consequences.forEach { put(consequenceToJson(it)) } })
                put("requests", JSONArray().apply { state.requests.forEach { put(requestToJson(it)) } })
                put("submissions", JSONArray().apply { state.submissions.forEach { put(submissionToJson(it)) } })
                put("routines", JSONArray().apply { state.routines.forEach { put(routineToJson(it)) } })
                put("goals", JSONArray().apply { state.goals.forEach { put(goalToJson(it)) } })
                put("letters", JSONArray().apply { state.letters.forEach { put(letterToJson(it)) } })
                put("reviewPlan", reviewPlanToJson(state.reviewPlan))
            })
        }
    }

    // ---- Validation & Decoding ----

    private fun fail(errors: MutableList<String>, path: String, msg: String) {
        errors.add("$path: $msg")
    }

    private fun validateMeta(obj: JSONObject, path: String, errors: MutableList<String>, tsKeys: List<String>) {
        val id = obj.opt("id") as? String
        if (id == null || !PupConstants.ID_RE.matches(id)) fail(errors, "$path.id", "invalid id")
        for (k in tsKeys) {
            if (Validation.strictLong(obj.opt(k)) == null) fail(errors, "$path.$k", "invalid timestamp")
        }
        for (k in listOf("by", "updatedBy", "createdBy")) {
            if (obj.has(k) && !obj.isNull(k)) {
                val s = obj.opt(k) as? String
                if (s == null || s.length > PupLimits.ID_LENGTH) fail(errors, "$path.$k", "invalid")
            }
        }
        if (obj.opt("deleted") !is Boolean) fail(errors, "$path.deleted", "must be true/false")
    }

    private fun checkUnique(arr: JSONArray, path: String, errors: MutableList<String>) {
        val seen = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            val id = x.opt("id") as? String ?: continue
            if (!seen.add(id)) fail(errors, "$path[$i].id", "duplicate id")
        }
    }

    fun cleanSettings(sObj: Any?, errors: MutableList<String>, path: String): Settings {
        val out = Settings()
        if (sObj == null || sObj === JSONObject.NULL) return out
        if (sObj !is JSONObject) {
            fail(errors, path, "must be an object")
            return out
        }
        fun boolVal(key: String): Boolean? {
            if (!sObj.has(key) || sObj.isNull(key)) return null
            val v = sObj.opt(key)
            if (v !is Boolean) { fail(errors, "$path.$key", "must be true/false"); return null }
            return v
        }
        fun pickVal(key: String, allowed: Collection<String>): String? {
            if (!sObj.has(key) || sObj.isNull(key)) return null
            val v = sObj.opt(key) as? String
            if (v == null || v !in allowed) { fail(errors, "$path.$key", "unsupported value"); return null }
            return v
        }
        boolVal("notifications")?.let { out.notifications = it }
        boolVal("quietEnabled")?.let { out.quietEnabled = it }
        boolVal("paused")?.let { out.paused = it }
        boolVal("checkinReminder")?.let { out.checkinReminder = it }
        boolVal("live")?.let { out.live = it }
        boolVal("countdown")?.let { out.countdown = it }
        boolVal("bgCheck")?.let { out.bgCheck = it }
        boolVal("widgetNames")?.let { out.widgetNames = it }

        pickVal("sound", PupConstants.SOUNDS)?.let { out.sound = it }
        pickVal("notificationPrivacy", PupConstants.PRIVACY)?.let { out.notificationPrivacy = it }
        pickVal("roleNames", PupConstants.ROLE_NAMES.keys)?.let { out.roleNames = it }
        pickVal("activityKeep", PupConstants.ACTIVITY_KEEP.keys)?.let { out.activityKeep = it }
        pickVal("notesKeep", PupConstants.ACTIVITY_KEEP.keys)?.let { out.notesKeep = it }

        if (sObj.has("checkinTime") && !sObj.isNull("checkinTime")) {
            val t = sObj.opt("checkinTime") as? String
            if (DateRecurrence.parseHHMM(t) == null) fail(errors, "$path.checkinTime", "must be HH:mm")
            else out.checkinTime = t!!
        }
        if (sObj.has("volume") && !sObj.isNull("volume")) {
            val v = (sObj.opt("volume") as? Number)?.toDouble()
            if (v == null || !v.isFinite() || v < 0.0 || v > 1.0) fail(errors, "$path.volume", "must be 0–1")
            else out.volume = v
        }
        if (sObj.has("leadMinutes") && !sObj.isNull("leadMinutes")) {
            val lm = Validation.strictInt(sObj.opt("leadMinutes"))
            if (lm == null || lm < 0 || lm > 10080) fail(errors, "$path.leadMinutes", "invalid")
            else out.leadMinutes = lm
        }
        if (sObj.has("quietStart") && !sObj.isNull("quietStart")) {
            val t = sObj.opt("quietStart") as? String
            if (DateRecurrence.parseHHMM(t) == null) fail(errors, "$path.quietStart", "must be HH:mm")
            else out.quietStart = t!!
        }
        if (sObj.has("quietEnd") && !sObj.isNull("quietEnd")) {
            val t = sObj.opt("quietEnd") as? String
            if (DateRecurrence.parseHHMM(t) == null) fail(errors, "$path.quietEnd", "must be HH:mm")
            else out.quietEnd = t!!
        }
        if (sObj.has("pausedAt") && !sObj.isNull("pausedAt")) {
            val pa = Validation.strictLong(sObj.opt("pausedAt"))
            if (pa == null) fail(errors, "$path.pausedAt", "invalid")
            else out.pausedAt = pa
        }
        return out
    }

    fun cleanProfile(pObj: Any?, errors: MutableList<String>, path: String): Profile {
        val out = Profile()
        if (pObj == null || pObj === JSONObject.NULL) return out
        if (pObj !is JSONObject) {
            fail(errors, path, "must be an object")
            return out
        }
        if (pObj.has("name") && !pObj.isNull("name")) {
            val n = pObj.opt("name") as? String
            if (n == null || n.length > PupLimits.NAME) fail(errors, "$path.name", "invalid")
            else out.name = CoreHelpers.cleanText(n, PupLimits.NAME).ifEmpty { "Pup" }
        }
        fun pickVal(key: String, allowed: Collection<String>): String? {
            if (!pObj.has(key) || pObj.isNull(key)) return null
            val v = pObj.opt(key) as? String
            if (v == null || v !in allowed) { fail(errors, "$path.$key", "unsupported value"); return null }
            return v
        }
        pickVal("role", PupConstants.ROLES)?.let { out.role = it }
        pickVal("avatar", PupConstants.ALL_AVATARS)?.let { out.avatar = it }
        pickVal("collar", PupConstants.COLLARS)?.let { out.collar = it }
        pickVal("theme", PupConstants.THEMES)?.let { out.theme = it }
        pickVal("frame", PupConstants.AVATAR_FRAMES)?.let { out.frame = it }
        pickVal("badge", PupConstants.AVATAR_BADGES)?.let { out.badge = it }
        if (pObj.has("photo") && !pObj.isNull("photo")) {
            val ph = pObj.opt("photo") as? String
            if (ph != null && ph.isNotEmpty()) {
                if (!Validation.validPhoto(ph)) fail(errors, "$path.photo", "must be a small picture")
                else out.photo = ph
            }
        }
        return out
    }

    fun cleanReviewPlan(pObj: Any?, errors: MutableList<String>, path: String): ReviewPlan {
        if (pObj == null || pObj === JSONObject.NULL) return ReviewPlan()
        if (pObj !is JSONObject) { fail(errors, path, "invalid"); return ReviewPlan() }
        val months = Validation.strictInt(pObj.opt("months"))
        val updatedAt = Validation.strictLong(pObj.opt("updatedAt"))
        val updatedBy = pObj.opt("updatedBy") as? String
        if (months == null || months !in PupConstants.REVIEW_MONTHS || updatedAt == null || updatedBy == null || updatedBy.length > PupLimits.ID_LENGTH) {
            fail(errors, path, "invalid")
            return ReviewPlan()
        }
        return ReviewPlan(months, updatedAt, updatedBy)
    }

    fun cleanPartner(pObj: Any?): PartnerInfo? {
        if (pObj !is JSONObject) return null
        val deviceId = pObj.opt("deviceId") as? String ?: return null
        if (!PupConstants.ID_RE.matches(deviceId)) return null
        val name = CoreHelpers.cleanText(pObj.opt("name"), PupLimits.NAME).ifEmpty { "Partner" }
        val role = (pObj.opt("role") as? String)?.takeIf { it in PupConstants.ROLES } ?: "solo"
        val pairedAt = Validation.strictLong(pObj.opt("pairedAt")) ?: 0L
        val lObj = pObj.optJSONObject("lock")
        var lock: RoleLock? = null
        if (lObj != null) {
            val ow = lObj.opt("owner") as? String
            val pu = lObj.opt("pup") as? String
            if (ow != null && pu != null && PupConstants.ID_RE.matches(ow) && PupConstants.ID_RE.matches(pu) && ow != pu) {
                lock = RoleLock(ow, pu, Validation.strictLong(lObj.opt("at")) ?: 0L)
            }
        }
        return PartnerInfo(deviceId, name, role, pairedAt, lock)
    }

    fun cleanMembers(mObj: Any?): MutableMap<String, Member>? {
        if (mObj !is JSONObject) return null
        val out = linkedMapOf<String, Member>()
        val keys = mObj.keys()
        var n = 0
        while (keys.hasNext()) {
            val id = keys.next()
            val v = mObj.optJSONObject(id) ?: continue
            if (!PupConstants.ID_RE.matches(id) || ++n > 8) continue
            out[id] = Member(
                name = CoreHelpers.cleanText(v.opt("name"), PupLimits.NAME).ifEmpty { "Pup" },
                role = (v.opt("role") as? String)?.takeIf { it in PupConstants.ROLES } ?: "solo",
                avatar = (v.opt("avatar") as? String)?.takeIf { it in PupConstants.ALL_AVATARS } ?: "🐶",
                collar = (v.opt("collar") as? String)?.takeIf { it in PupConstants.COLLARS } ?: "pink",
                frame = (v.opt("frame") as? String)?.takeIf { it in PupConstants.AVATAR_FRAMES } ?: "auto",
                badge = (v.opt("badge") as? String)?.takeIf { it in PupConstants.AVATAR_BADGES } ?: "",
                photo = (v.opt("photo") as? String)?.takeIf { Validation.validPhoto(it) } ?: "",
                paused = v.opt("paused") == true,
                updatedAt = Validation.strictLong(v.opt("updatedAt")) ?: 0L
            )
        }
        return out
    }

    fun cleanHiddenNotes(arr: JSONArray?): MutableList<String> {
        if (arr == null) return mutableListOf()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.opt(i) as? String ?: continue
            if (PupConstants.ID_RE.matches(s)) out.add(s)
        }
        val cap = PupLimits.NOTES * 2
        return if (out.size > cap) out.subList(out.size - cap, out.size).toMutableList() else out
    }

    fun validateData(d: Any?): DataValidationResult {
        val errors = mutableListOf<String>()
        if (d !is JSONObject) return DataValidationResult(false, listOf("data: must be an object"))
        for (k in listOf("tasks", "ledger", "rewards")) {
            if (d.opt(k) !is JSONArray) fail(errors, k, "must be a list")
        }
        for (k in listOf("activity", "checkins", "notes", "agreements", "consequences", "requests", "submissions", "routines", "goals", "letters")) {
            if (d.has(k) && !d.isNull(k) && d.opt(k) !is JSONArray) fail(errors, k, "must be a list")
        }
        if (errors.isNotEmpty()) return DataValidationResult(false, errors)

        val tasksArr = d.getJSONArray("tasks")
        val ledgerArr = d.getJSONArray("ledger")
        val rewardsArr = d.getJSONArray("rewards")
        val activityArr = d.optJSONArray("activity") ?: JSONArray()
        val checkinsArr = d.optJSONArray("checkins") ?: JSONArray()
        val notesArr = d.optJSONArray("notes") ?: JSONArray()
        val agreementsArr = d.optJSONArray("agreements") ?: JSONArray()
        val consequencesArr = d.optJSONArray("consequences") ?: JSONArray()
        val requestsArr = d.optJSONArray("requests") ?: JSONArray()
        val subsArr = d.optJSONArray("submissions") ?: JSONArray()
        val routinesArr = d.optJSONArray("routines") ?: JSONArray()
        val goalsArr = d.optJSONArray("goals") ?: JSONArray()
        val lettersArr = d.optJSONArray("letters") ?: JSONArray()

        if (subsArr.length() > PupLimits.SUBMISSIONS * 2) fail(errors, "submissions", "too many entries")
        if (routinesArr.length() > PupLimits.ROUTINES * 5) fail(errors, "routines", "too many entries")
        if (goalsArr.length() > PupLimits.GOALS * 5) fail(errors, "goals", "too many entries")
        if (lettersArr.length() > PupLimits.LETTERS * 2) fail(errors, "letters", "too many entries")
        if (checkinsArr.length() > PupLimits.CHECKINS * 2) fail(errors, "checkins", "too many entries")
        if (notesArr.length() > PupLimits.NOTES * 2) fail(errors, "notes", "too many entries")
        if (agreementsArr.length() > PupLimits.AGREEMENTS * 5) fail(errors, "agreements", "too many entries")
        if (consequencesArr.length() > PupLimits.CONSEQUENCES * 2) fail(errors, "consequences", "too many entries")
        if (requestsArr.length() > PupLimits.REQUESTS * 2) fail(errors, "requests", "too many entries")
        if (tasksArr.length() > PupLimits.TASKS) fail(errors, "tasks", "too many tasks")
        if (ledgerArr.length() > PupLimits.LEDGER) fail(errors, "ledger", "too many entries")
        if (rewardsArr.length() > PupLimits.REWARDS * 5) fail(errors, "rewards", "too many rewards")
        if (errors.isNotEmpty()) return DataValidationResult(false, errors)

        val tasks = mutableListOf<PupTask>()
        for (i in 0 until tasksArr.length()) {
            val t = tasksArr.optJSONObject(i)
            val p = "tasks[$i]"
            if (t == null) { fail(errors, p, "must be an object"); continue }
            val id = t.opt("id") as? String ?: ""
            if (!PupConstants.ID_RE.matches(id)) fail(errors, "$p.id", "invalid id")
            val tv = Validation.validateTaskInput(
                t.opt("title") as? String, t.opt("due") as? String, t.opt("points"),
                t.opt("note") as? String, t.opt("repeat"), t.opt("proof"), strict = true
            )
            tv.errors.forEach { fail(errors, "$p.${it.field}", it.message) }
            val seriesId = t.opt("seriesId") as? String ?: ""
            if (!PupConstants.ID_RE.matches(seriesId)) fail(errors, "$p.seriesId", "invalid id")
            val createdAt = Validation.strictLong(t.opt("createdAt")) ?: -1L
            if (createdAt < 0) fail(errors, "$p.createdAt", "invalid timestamp")
            val updatedAt = Validation.strictLong(t.opt("updatedAt")) ?: -1L
            if (updatedAt < 0) fail(errors, "$p.updatedAt", "invalid timestamp")
            val updatedBy = t.opt("updatedBy") as? String
            if (updatedBy == null || updatedBy.length > PupLimits.ID_LENGTH) fail(errors, "$p.updatedBy", "invalid")
            val deleted = t.opt("deleted")
            if (deleted !is Boolean) fail(errors, "$p.deleted", "must be true/false")
            val assignee: String? = if (t.has("assignee") && !t.isNull("assignee")) {
                val a = t.opt("assignee") as? String
                if (a == null || (a.isNotEmpty() && !PupConstants.ID_RE.matches(a))) { fail(errors, "$p.assignee", "invalid"); null }
                else a.ifEmpty { null }
            } else null
            val routineId: String? = if (t.has("routineId") && !t.isNull("routineId")) {
                val r = t.opt("routineId") as? String
                if (r == null || !PupConstants.ID_RE.matches(r)) { fail(errors, "$p.routineId", "invalid"); null }
                else r
            } else null
            tv.value?.let {
                tasks.add(PupTask(id, it.title, it.due, it.points, it.note, it.repeat, it.proof, assignee, routineId, seriesId, createdAt, updatedAt, updatedBy ?: "", deleted == true))
            }
        }
        checkUnique(tasksArr, "tasks", errors)

        val ledger = mutableListOf<LedgerEntry>()
        for (i in 0 until ledgerArr.length()) {
            val e = ledgerArr.optJSONObject(i)
            val p = "ledger[$i]"
            if (e == null) { fail(errors, p, "must be an object"); continue }
            val id = e.opt("id") as? String ?: ""
            if (!PupConstants.ID_RE.matches(id)) fail(errors, "$p.id", "invalid id")
            val type = e.opt("type") as? String ?: ""
            if (type !in PupConstants.LEDGER_TYPES) fail(errors, "$p.type", "unknown type")
            val pts = Validation.strictInt(e.opt("points"))
            if (pts == null || abs(pts) > 100_000) fail(errors, "$p.points", "invalid")
            val at = Validation.strictLong(e.opt("at"))
            if (at == null) fail(errors, "$p.at", "invalid timestamp")
            val by = e.opt("by") as? String
            if (by == null || by.length > PupLimits.ID_LENGTH) fail(errors, "$p.by", "invalid")
            val taskId = e.opt("taskId") as? String
            if (type in listOf("complete", "reopen", "miss", "excuse", "forgive") && (taskId == null || !PupConstants.ID_RE.matches(taskId))) {
                fail(errors, "$p.taskId", "invalid")
            }
            if (pts != null) {
                if (type == "miss" && pts > 0) fail(errors, "$p.points", "must not be positive")
                if (type == "forgive" && pts < 0) fail(errors, "$p.points", "must not be negative")
                if (type == "excuse" && pts != 0) fail(errors, "$p.points", "must be 0")
                if (type == "complete" && pts < 0) fail(errors, "$p.points", "must not be negative")
                if (type == "redeem" && pts > 0) fail(errors, "$p.points", "must not be positive")
            }
            val title = if (e.has("title") && !e.isNull("title")) {
                val s = e.opt("title") as? String
                if (s == null || s.length > 140) { fail(errors, "$p.title", "invalid"); "" } else CoreHelpers.cleanText(s, 140)
            } else ""
            val `for`: String? = if (e.has("for") && !e.isNull("for")) {
                val s = e.opt("for") as? String
                if (s == null || !PupConstants.ID_RE.matches(s)) { fail(errors, "$p.for", "invalid"); null } else s
            } else null
            val rewardId = (e.opt("rewardId") as? String)?.takeIf { PupConstants.ID_RE.matches(it) }
            val due = (e.opt("due") as? String)?.takeIf { DateRecurrence.parseLocal(it) != null }
            ledger.add(LedgerEntry(id, type, taskId?.takeIf { it.isNotEmpty() }, rewardId, title, pts ?: 0, at ?: 0L, by ?: "", `for`, due))
        }
        checkUnique(ledgerArr, "ledger", errors)

        val rewards = mutableListOf<PupReward>()
        for (i in 0 until rewardsArr.length()) {
            val r = rewardsArr.optJSONObject(i)
            val p = "rewards[$i]"
            if (r == null) { fail(errors, p, "must be an object"); continue }
            val id = r.opt("id") as? String ?: ""
            if (!PupConstants.ID_RE.matches(id)) fail(errors, "$p.id", "invalid id")
            val rv = Validation.validateRewardInput(r.opt("title") as? String, r.opt("cost"), r.opt("emoji") as? String, r.opt("description") as? String, strict = true)
            rv.errors.forEach { fail(errors, "$p.${it.field}", it.message) }
            val updatedAt = Validation.strictLong(r.opt("updatedAt"))
            if (updatedAt == null) fail(errors, "$p.updatedAt", "invalid timestamp")
            if (r.opt("deleted") !is Boolean) fail(errors, "$p.deleted", "must be true/false")
            val v = rv.value!!
            rewards.add(PupReward(id, v.title, v.emoji, v.cost, v.description, updatedAt ?: 0L, (r.opt("updatedBy") as? String ?: "").take(PupLimits.ID_LENGTH), r.opt("deleted") == true))
        }
        checkUnique(rewardsArr, "rewards", errors)

        val activity = mutableListOf<ActivityEntry>()
        for (i in 0 until activityArr.length()) {
            val a = activityArr.optJSONObject(i) ?: continue
            val id = a.opt("id") as? String ?: continue
            val at = Validation.strictLong(a.opt("at")) ?: continue
            if (!PupConstants.ID_RE.matches(id)) continue
            activity.add(ActivityEntry(id, at, (a.opt("by") as? String ?: "").take(PupLimits.ID_LENGTH), CoreHelpers.cleanText(a.opt("type"), 32), CoreHelpers.cleanText(a.opt("ref"), PupLimits.ID_LENGTH), CoreHelpers.cleanText(a.opt("text"), 140)))
        }
        val cleanAct = if (activity.size > PupLimits.ACTIVITY) activity.subList(activity.size - PupLimits.ACTIVITY, activity.size).toMutableList() else activity

        val checkins = mutableListOf<Checkin>()
        for (i in 0 until checkinsArr.length()) {
            val c = checkinsArr.optJSONObject(i)
            val p = "checkins[$i]"
            if (c == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(c, p, errors, listOf("at", "updatedAt"))
            if (c.opt("by") !is String) fail(errors, "$p.by", "invalid")
            val rawNeeds = (c.opt("needs") as? JSONArray)?.let { arr -> List(arr.length()) { idx -> arr.opt(idx) } }
            val cv = Validation.validateCheckinInput(c.opt("color") as? String, c.opt("mood"), rawNeeds, c.has("needs"), c.opt("note"), c.opt("private"), strict = true)
            cv.errors.forEach { fail(errors, "$p.${it.field}", it.message) }
            val v = cv.value!!
            val by = c.opt("by") as? String ?: ""
            checkins.add(Checkin(c.optString("id"), Validation.strictLong(c.opt("at")) ?: 0L, by, v.color, v.mood, v.needs, v.note, v.`private`, Validation.strictLong(c.opt("updatedAt")) ?: 0L, (c.opt("updatedBy") as? String) ?: by, c.opt("deleted") == true))
        }
        checkUnique(checkinsArr, "checkins", errors)

        val notes = mutableListOf<KindNote>()
        for (i in 0 until notesArr.length()) {
            val n = notesArr.optJSONObject(i)
            val p = "notes[$i]"
            if (n == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(n, p, errors, listOf("at", "updatedAt"))
            if (n.opt("by") !is String) fail(errors, "$p.by", "invalid")
            val to = n.opt("to") as? String
            if (to == null || (to.isNotEmpty() && !PupConstants.ID_RE.matches(to))) fail(errors, "$p.to", "invalid")
            val clicks = if (n.has("clicks") && !n.isNull("clicks")) Validation.strictInt(n.opt("clicks")) else 0
            if (clicks == null || clicks < 0 || clicks > PupLimits.CLICKS) fail(errors, "$p.clicks", "invalid")
            val deleted = n.opt("deleted") == true
            val text = n.opt("text") as? String
            if (text == null || text.length > PupLimits.NOTE_TEXT || (!deleted && (clicks ?: 0) == 0 && CoreHelpers.cleanText(text, PupLimits.NOTE_TEXT).isEmpty())) {
                fail(errors, "$p.text", "invalid")
            }
            val emoji = n.opt("emoji") as? String
            if (emoji == null || emoji !in PupConstants.NOTE_EMOJI) fail(errors, "$p.emoji", "unsupported value")
            val points = Validation.strictInt(n.opt("points"))
            if (points == null || points < 0 || points > PupLimits.PRAISE_MAX) fail(errors, "$p.points", "invalid")
            val by = n.opt("by") as? String ?: ""
            notes.add(KindNote(n.optString("id"), Validation.strictLong(n.opt("at")) ?: 0L, by, to ?: "", CoreHelpers.cleanText(text, PupLimits.NOTE_TEXT), emoji ?: PupConstants.NOTE_EMOJI[0], points ?: 0, clicks ?: 0, Validation.strictLong(n.opt("updatedAt")) ?: 0L, (n.opt("updatedBy") as? String) ?: by, deleted))
        }
        checkUnique(notesArr, "notes", errors)

        val agreements = mutableListOf<Agreement>()
        for (i in 0 until agreementsArr.length()) {
            val a = agreementsArr.optJSONObject(i)
            val p = "agreements[$i]"
            if (a == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(a, p, errors, listOf("createdAt", "updatedAt"))
            val createdBy = a.opt("createdBy") as? String
            if (createdBy == null) fail(errors, "$p.createdBy", "invalid")
            val av = Validation.validateAgreementInput(a.opt("kind") as? String, a.opt("title"), a.opt("details"), if (a.isNull("reviewOn")) "" else a.optString("reviewOn", ""), a.opt("points"), strict = true)
            av.errors.forEach { fail(errors, "$p.${it.field}", it.message) }
            val consents = mutableMapOf<String, Consent>()
            val csObj = a.opt("consents")
            if (csObj !is JSONObject) fail(errors, "$p.consents", "must be an object")
            else {
                if (csObj.length() > 8) fail(errors, "$p.consents", "too many entries")
                val cKeys = csObj.keys()
                while (cKeys.hasNext()) {
                    val cid = cKeys.next()
                    val co = csObj.optJSONObject(cid)
                    val cv = co?.let { Validation.strictLong(it.opt("v")) }
                    val cat = co?.let { Validation.strictLong(it.opt("at")) }
                    val cyes = co?.opt("yes")
                    if (!PupConstants.ID_RE.matches(cid) || co == null || cv == null || cat == null || cyes !is Boolean) {
                        fail(errors, "$p.consents.$cid", "invalid")
                    } else consents[cid] = Consent(cv, cyes, cat)
                }
            }
            val reviews = mutableMapOf<String, Long>()
            if (a.has("reviews") && !a.isNull("reviews")) {
                val rvObj = a.opt("reviews")
                if (rvObj !is JSONObject || rvObj.length() > 8) fail(errors, "$p.reviews", "invalid")
                else {
                    val rKeys = rvObj.keys()
                    while (rKeys.hasNext()) {
                        val rid = rKeys.next()
                        val rat = Validation.strictLong(rvObj.opt(rid))
                        if (!PupConstants.ID_RE.matches(rid) || rat == null) fail(errors, "$p.reviews", "invalid")
                        else reviews[rid] = rat
                    }
                }
            }
            val v = av.value!!
            val cBy = createdBy ?: ""
            agreements.add(Agreement(a.optString("id"), v.kind, v.title, v.details, v.reviewOn, v.points, Validation.strictLong(a.opt("createdAt")) ?: 0L, cBy, Validation.strictLong(a.opt("updatedAt")) ?: 0L, (a.opt("updatedBy") as? String) ?: cBy, a.opt("deleted") == true, consents, reviews))
        }
        checkUnique(agreementsArr, "agreements", errors)

        val consequences = mutableListOf<Consequence>()
        for (i in 0 until consequencesArr.length()) {
            val q = consequencesArr.optJSONObject(i)
            val p = "consequences[$i]"
            if (q == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(q, p, errors, listOf("at", "updatedAt"))
            for (k in listOf("by", "to", "agreementId")) {
                val s = q.opt(k) as? String
                if (s == null || !PupConstants.ID_RE.matches(s)) fail(errors, "$p.$k", "invalid")
            }
            val t = q.opt("title") as? String
            if (t == null || t.length > PupLimits.AGREEMENT_TITLE) fail(errors, "$p.title", "invalid")
            val det = q.opt("details") as? String
            if (det == null || det.length > PupLimits.AGREEMENT_DETAILS) fail(errors, "$p.details", "invalid")
            val rsn = q.opt("reason") as? String
            if (rsn == null || rsn.length > PupLimits.CONSEQUENCE_REASON) fail(errors, "$p.reason", "invalid")
            val pts = Validation.strictInt(q.opt("points"))
            if (pts == null || pts < 0 || pts > PupLimits.PENALTY_MAX) fail(errors, "$p.points", "invalid")
            val st = q.opt("status") as? String
            if (st == null || st !in PupConstants.CONSEQUENCE_STATUS) fail(errors, "$p.status", "unsupported value")
            val by = q.optString("by")
            consequences.add(Consequence(q.optString("id"), Validation.strictLong(q.opt("at")) ?: 0L, by, q.optString("to"), q.optString("agreementId"), CoreHelpers.cleanText(t, PupLimits.AGREEMENT_TITLE), CoreHelpers.cleanText(det, PupLimits.AGREEMENT_DETAILS), pts ?: 0, CoreHelpers.cleanText(rsn, PupLimits.CONSEQUENCE_REASON), st ?: "pending", Validation.strictLong(q.opt("updatedAt")) ?: 0L, (q.opt("updatedBy") as? String) ?: by, q.opt("deleted") == true))
        }
        checkUnique(consequencesArr, "consequences", errors)

        val requests = mutableListOf<PupRequest>()
        for (i in 0 until requestsArr.length()) {
            val q = requestsArr.optJSONObject(i)
            val p = "requests[$i]"
            if (q == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(q, p, errors, listOf("at", "updatedAt"))
            for (k in listOf("by", "to")) {
                val s = q.opt(k) as? String
                if (s == null || !PupConstants.ID_RE.matches(s)) fail(errors, "$p.$k", "invalid")
            }
            val kind = q.opt("kind") as? String
            if (kind == null || kind !in PupConstants.REQUEST_KINDS) fail(errors, "$p.kind", "unsupported value")
            val st = q.opt("status") as? String
            if (st == null || st !in PupConstants.REQUEST_STATUS) fail(errors, "$p.status", "unsupported value")
            for ((k, max) in listOf("text" to PupLimits.REQUEST_TEXT, "reply" to PupLimits.REQUEST_TEXT, "title" to PupLimits.REWARD_TITLE)) {
                val s = q.opt(k) as? String
                if (s == null || s.length > max) fail(errors, "$p.$k", "invalid")
            }
            val rwId = q.opt("rewardId") as? String
            if (rwId == null || (rwId.isNotEmpty() && !PupConstants.ID_RE.matches(rwId))) fail(errors, "$p.rewardId", "invalid")
            val cost = Validation.strictInt(q.opt("cost"))
            if (cost == null || cost < 0 || cost > PupLimits.REWARD_COST_MAX) fail(errors, "$p.cost", "invalid")
            val by = q.optString("by")
            requests.add(PupRequest(q.optString("id"), Validation.strictLong(q.opt("at")) ?: 0L, by, q.optString("to"), kind ?: "permission", CoreHelpers.cleanText(q.opt("text"), PupLimits.REQUEST_TEXT), rwId ?: "", CoreHelpers.cleanText(q.opt("title"), PupLimits.REWARD_TITLE), cost ?: 0, st ?: "pending", CoreHelpers.cleanText(q.opt("reply"), PupLimits.REQUEST_TEXT), Validation.strictLong(q.opt("updatedAt")) ?: 0L, (q.opt("updatedBy") as? String) ?: by, q.opt("deleted") == true))
        }
        checkUnique(requestsArr, "requests", errors)

        val subs = mutableListOf<ProofSubmission>()
        for (i in 0 until subsArr.length()) {
            val x = subsArr.optJSONObject(i)
            val p = "submissions[$i]"
            if (x == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(x, p, errors, listOf("at", "updatedAt", "reviewedAt"))
            val taskId = x.opt("taskId") as? String
            if (taskId == null || !PupConstants.ID_RE.matches(taskId)) fail(errors, "$p.taskId", "invalid")
            val by = x.opt("by") as? String
            if (by == null || !PupConstants.ID_RE.matches(by)) fail(errors, "$p.by", "invalid")
            val rvBy = x.opt("reviewedBy") as? String
            if (rvBy == null || (rvBy.isNotEmpty() && !PupConstants.ID_RE.matches(rvBy))) fail(errors, "$p.reviewedBy", "invalid")
            val st = x.opt("status") as? String
            if (st == null || st !in PupConstants.PROOF_STATUS) fail(errors, "$p.status", "unsupported value")
            val phArr = x.opt("photos") as? JSONArray
            val photos = mutableListOf<String>()
            var phOk = phArr != null && phArr.length() <= PupLimits.PROOF_PHOTOS_MAX
            if (phArr != null) {
                for (j in 0 until phArr.length()) {
                    val ph = phArr.opt(j) as? String
                    if (ph == null || !PupConstants.PHOTO_ID_RE.matches(ph)) phOk = false
                    else photos.add(ph)
                }
            }
            if (!phOk) fail(errors, "$p.photos", "invalid")
            val audio = x.opt("audio") as? String
            if (audio == null || (audio.isNotEmpty() && !PupConstants.AUDIO_ID_RE.matches(audio))) fail(errors, "$p.audio", "invalid")
            for ((k, max) in listOf("title" to PupLimits.TITLE, "note" to PupLimits.PROOF_NOTE, "reply" to PupLimits.PROOF_NOTE)) {
                val s = x.opt(k) as? String
                if (s == null || s.length > max) fail(errors, "$p.$k", "invalid")
            }
            val safeBy = by ?: ""
            subs.add(ProofSubmission(x.optString("id"), taskId ?: "", CoreHelpers.cleanText(x.opt("title"), PupLimits.TITLE), Validation.strictLong(x.opt("at")) ?: 0L, safeBy, photos, audio ?: "", CoreHelpers.cleanText(x.opt("note"), PupLimits.PROOF_NOTE), st ?: "pending", CoreHelpers.cleanText(x.opt("reply"), PupLimits.PROOF_NOTE), Validation.strictLong(x.opt("reviewedAt")) ?: 0L, rvBy ?: "", Validation.strictLong(x.opt("updatedAt")) ?: 0L, (x.opt("updatedBy") as? String) ?: safeBy, x.opt("deleted") == true))
        }
        checkUnique(subsArr, "submissions", errors)

        val routines = mutableListOf<Routine>()
        for (i in 0 until routinesArr.length()) {
            val r = routinesArr.optJSONObject(i)
            val p = "routines[$i]"
            if (r == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(r, p, errors, listOf("createdAt", "updatedAt"))
            val cBy = r.opt("createdBy") as? String
            if (cBy == null) fail(errors, "$p.createdBy", "invalid")
            val start = r.opt("start") as? String
            if (DateRecurrence.parseDateKey(start) == null) fail(errors, "$p.start", "invalid date")
            val dArr = r.opt("days") as? JSONArray
            val dList = dArr?.let { a -> List(a.length()) { idx -> a.opt(idx) } }
            val sArr = r.opt("steps") as? JSONArray
            val stepInputs = mutableListOf<Validation.RoutineStepInput>()
            if (sArr != null) {
                for (j in 0 until sArr.length()) {
                    val so = sArr.optJSONObject(j)
                    if (so == null) stepInputs.add(Validation.RoutineStepInput(null, "", -1, null))
                    else {
                        val sp = so.opt("proof")
                        if (sp != null && sp !== JSONObject.NULL) {
                            if (sp !is JSONObject || Validation.strictInt(sp.opt("photos")) !in 0..PupLimits.PROOF_PHOTOS_MAX || sp.opt("voice") !is Boolean) {
                                fail(errors, "$p.steps", "Proof settings are not valid.")
                            }
                        }
                        val pts = Validation.strictInt(so.opt("points")) ?: -1
                        stepInputs.add(Validation.RoutineStepInput(so.opt("id") as? String, so.optString("title", ""), pts, Validation.normalizeProofObj(sp)))
                    }
                }
            }
            val rv = Validation.validateRoutineInput(r.opt("title"), r.opt("emoji") as? String, dList, r.opt("by") as? String, r.opt("bonus"), if (sArr == null) emptyList() else stepInputs, r.opt("active"), strict = true)
            rv.errors.forEach { fail(errors, "$p.${it.field}", it.message) }
            val v = rv.value!!
            val safeCby = cBy ?: ""
            routines.add(Routine(r.optString("id"), v.title, v.emoji, v.days, v.by, v.bonus, v.steps, v.active, start ?: "", Validation.strictLong(r.opt("createdAt")) ?: 0L, safeCby, Validation.strictLong(r.opt("updatedAt")) ?: 0L, (r.opt("updatedBy") as? String) ?: safeCby, r.opt("deleted") == true))
        }
        checkUnique(routinesArr, "routines", errors)

        val goals = mutableListOf<TrainingGoal>()
        for (i in 0 until goalsArr.length()) {
            val g = goalsArr.optJSONObject(i)
            val p = "goals[$i]"
            if (g == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(g, p, errors, listOf("createdAt", "updatedAt"))
            val cBy = g.opt("createdBy") as? String
            if (cBy == null) fail(errors, "$p.createdBy", "invalid")
            val stArr = g.opt("stages") as? JSONArray
            val stageInputs = mutableListOf<Validation.GoalStageInput>()
            if (stArr != null) {
                for (j in 0 until stArr.length()) {
                    val so = stArr.optJSONObject(j)
                    if (so == null) stageInputs.add(Validation.GoalStageInput(null, "", -1))
                    else {
                        val round = Validation.strictInt(so.opt("round"))
                        if (round == null) fail(errors, "$p.stages", "Invalid stage.")
                        stageInputs.add(Validation.GoalStageInput(
                            id = so.opt("id") as? String,
                            title = so.optString("title", ""),
                            points = Validation.strictInt(so.opt("points")) ?: -1,
                            doneAt = Validation.strictLong(so.opt("doneAt")) ?: -1L,
                            doneBy = so.optString("doneBy", ""),
                            round = round ?: 0
                        ))
                    }
                }
            }
            val gv = Validation.validateGoalInput(g.opt("title"), g.opt("emoji") as? String, g.opt("details"), if (stArr == null) emptyList() else stageInputs, strict = true)
            gv.errors.forEach { fail(errors, "$p.${it.field}", it.message) }
            val v = gv.value!!
            val safeCby = cBy ?: ""
            goals.add(TrainingGoal(g.optString("id"), v.title, v.emoji, v.details, v.stages, Validation.strictLong(g.opt("createdAt")) ?: 0L, safeCby, Validation.strictLong(g.opt("updatedAt")) ?: 0L, (g.opt("updatedBy") as? String) ?: safeCby, g.opt("deleted") == true))
        }
        checkUnique(goalsArr, "goals", errors)

        val letters = mutableListOf<SealedLetter>()
        for (i in 0 until lettersArr.length()) {
            val l = lettersArr.optJSONObject(i)
            val p = "letters[$i]"
            if (l == null) { fail(errors, p, "must be an object"); continue }
            validateMeta(l, p, errors, listOf("at", "updatedAt", "openedAt"))
            for (k in listOf("by", "to")) {
                val s = l.opt(k) as? String
                if (s == null || !PupConstants.ID_RE.matches(s)) fail(errors, "$p.$k", "invalid")
            }
            val lv = Validation.validateLetterInput(l.opt("title"), l.opt("body"), if (l.isNull("opensAt")) "" else l.optString("opensAt", ""), if (l.isNull("goalId")) "" else l.optString("goalId", ""), strict = true)
            lv.errors.forEach { fail(errors, "$p.${it.field}", it.message) }
            val v = lv.value!!
            val by = l.optString("by")
            letters.add(SealedLetter(l.optString("id"), Validation.strictLong(l.opt("at")) ?: 0L, by, l.optString("to"), v.title, v.body, v.opensAt, v.goalId, Validation.strictLong(l.opt("openedAt")) ?: 0L, Validation.strictLong(l.opt("updatedAt")) ?: 0L, (l.opt("updatedBy") as? String) ?: by, l.opt("deleted") == true))
        }
        checkUnique(lettersArr, "letters", errors)

        val reviewPlan = cleanReviewPlan(d.opt("reviewPlan"), errors, "reviewPlan")
        val settings = cleanSettings(d.opt("settings"), errors, "settings")
        val profile = cleanProfile(d.opt("profile"), errors, "profile")
        if (errors.isNotEmpty()) return DataValidationResult(false, errors.take(20))

        return DataValidationResult(
            ok = true,
            data = ValidatedData(
                profile = profile,
                settings = settings,
                tasks = tasks,
                ledger = ledger,
                rewards = rewards,
                activity = cleanAct,
                checkins = Validation.trimNewest(checkins, PupLimits.CHECKINS, { it.at }, { it.id }),
                notes = Validation.trimNewest(notes, PupLimits.NOTES, { it.at }, { it.id }),
                agreements = agreements,
                consequences = Validation.trimNewest(consequences, PupLimits.CONSEQUENCES, { it.at }, { it.id }),
                requests = Validation.trimNewest(requests, PupLimits.REQUESTS, { it.at }, { it.id }),
                submissions = Validation.trimNewest(subs, PupLimits.SUBMISSIONS, { it.at }, { it.id }),
                routines = routines,
                goals = goals,
                letters = Validation.trimNewest(letters, PupLimits.LETTERS, { it.at }, { it.id }),
                reviewPlan = reviewPlan
            )
        )
    }

    fun migrateV1(v1: JSONObject, ctx: PupContext): DataValidationResult {
        val errors = mutableListOf<String>()
        val rawTasks = v1.opt("tasks") as? JSONArray ?: return DataValidationResult(false, listOf("tasks: must be a list"))
        if (rawTasks.length() > PupLimits.TASKS) return DataValidationResult(false, listOf("tasks: too many tasks"))
        val now = ctx.now
        val by = ctx.by
        val tasks = mutableListOf<PupTask>()
        val ledger = mutableListOf<LedgerEntry>()
        val seen = mutableSetOf<String>()
        var completedPoints = 0
        for (i in 0 until rawTasks.length()) {
            val t = rawTasks.optJSONObject(i)
            if (t == null) { fail(errors, "tasks[$i]", "must be an object"); continue }
            val tv = Validation.validateTaskInput(t.opt("title") as? String, t.opt("due") as? String, t.opt("points"), t.opt("note") as? String, t.opt("repeat"), null)
            if (!tv.ok) { tv.errors.forEach { fail(errors, "tasks[$i].${it.field}", it.message) }; continue }
            val rawId = t.opt("id")?.toString()?.replace(Regex("[^A-Za-z0-9_-]"), "")?.take(40)?.ifEmpty { "$i" } ?: "$i"
            var id = "t-v1-$rawId"
            while (id in seen) id += "x"
            seen.add(id)
            val v = tv.value!!
            tasks.add(PupTask(id, v.title, v.due, v.points, v.note, v.repeat, null, null, null, "s-v1-${id.drop(5)}", now, now, by, false))
            if (t.opt("done") == true) {
                ledger.add(LedgerEntry("l-v1-${id.drop(5)}", "complete", id, null, v.title, v.points, now, by, null, v.due))
                completedPoints += v.points
            }
        }
        if (errors.isNotEmpty()) return DataValidationResult(false, errors.take(20))
        val earnedNum = (v1.opt("earned") as? Number)?.toDouble()
        if (earnedNum != null && earnedNum.isFinite() && earnedNum >= 0.0 && earnedNum.roundToInt() != completedPoints) {
            ledger.add(LedgerEntry("l-v1-carry", "adjust", null, null, "Points carried over from version 1", earnedNum.roundToInt() - completedPoints, now, by))
        }
        val sObj = v1.optJSONObject("settings")
        val settings = Settings(leadMinutes = 0)
        if (sObj != null) {
            if (sObj.opt("notifications") is Boolean) settings.notifications = sObj.getBoolean("notifications")
            if (sObj.opt("clicker") is Boolean) settings.sound = if (sObj.getBoolean("clicker")) "clicker" else "off"
        }
        val profile = Profile()
        val nameStr = sObj?.opt("name") as? String
        val cleanName = CoreHelpers.cleanText(nameStr, PupLimits.NAME)
        if (cleanName.isNotEmpty()) profile.name = cleanName
        return DataValidationResult(
            ok = true,
            data = ValidatedData(
                profile = profile,
                settings = settings,
                tasks = tasks,
                ledger = ledger,
                rewards = PupCore.defaultRewards(now, by),
                activity = mutableListOf(),
                checkins = mutableListOf(),
                notes = mutableListOf(),
                agreements = mutableListOf(),
                consequences = mutableListOf(),
                requests = mutableListOf(),
                submissions = mutableListOf(),
                routines = mutableListOf(),
                goals = mutableListOf(),
                letters = mutableListOf(),
                reviewPlan = ReviewPlan()
            )
        )
    }

    fun parseBackup(text: String, ctx: PupContext): DataValidationResult {
        val obj = try { JSONObject(text) } catch (_: Exception) {
            return DataValidationResult(false, listOf("This file is not valid JSON."))
        }
        val fmt = obj.optString("format", "")
        if (fmt == PupConstants.LEGACY_BACKUP_FORMAT) return migrateV1(obj, ctx)
        if (fmt != PupConstants.BACKUP_FORMAT) return DataValidationResult(false, listOf("This is not a Pup Tracker backup."))
        if (Validation.strictInt(obj.opt("schemaVersion")) != PupConstants.SCHEMA_VERSION) {
            return DataValidationResult(false, listOf("Unsupported backup version ${obj.opt("schemaVersion")}."))
        }
        return validateData(obj.opt("data"))
    }

    fun validateSyncPayload(payloadText: String): SyncValidationResult {
        val obj = try { JSONObject(payloadText) } catch (_: Exception) {
            return SyncValidationResult(false, listOf("Not a Pup Tracker sync message."))
        }
        val fmt = obj.optString("format", "")
        if (fmt in PupConstants.OLD_SYNC_FORMATS) {
            return SyncValidationResult(false, listOf("Your partner's Pup Tracker is an older version. Update both phones to the same version."))
        }
        val fm = Regex("^pup-tracker-sync-v(\\d{1,4})$").matchEntire(fmt)
        val curVer = PupConstants.SYNC_FORMAT.substringAfterLast('v').toInt()
        if (fm != null && (fm.groupValues[1].toIntOrNull() ?: 0) > curVer) {
            return SyncValidationResult(false, listOf("Your partner's Pup Tracker is a newer version. Update this phone to the same version."))
        }
        val from = obj.opt("from") as? String
        if (fmt != PupConstants.SYNC_FORMAT || Validation.strictInt(obj.opt("schemaVersion")) != PupConstants.SCHEMA_VERSION || from == null || !PupConstants.ID_RE.matches(from)) {
            return SyncValidationResult(false, listOf("Not a Pup Tracker sync message."))
        }
        val dataObj = obj.optJSONObject("data") ?: return SyncValidationResult(false, listOf("data: must be an object"))
        val copy = JSONObject(dataObj.toString()).apply {
            remove("settings")
            remove("profile")
        }
        val v = validateData(copy)
        if (!v.ok || v.data == null) return SyncValidationResult(false, v.errors)
        val members = cleanMembers(dataObj.opt("members")) ?: mutableMapOf()
        return SyncValidationResult(true, emptyList(), from, v.data.copy(members = members))
    }

    fun loadState(raw: String?, now: Long): LoadStateResult {
        if (raw == null) return LoadStateResult(PupCore.createState(now = now), "new")
        return try {
            val obj = JSONObject(raw)
            val deviceId = obj.opt("deviceId") as? String
            if (Validation.strictInt(obj.opt("schemaVersion")) == PupConstants.SCHEMA_VERSION && deviceId != null && PupConstants.ID_RE.matches(deviceId)) {
                val v = validateData(obj)
                if (v.ok && v.data != null) {
                    val st = PupCore.createState(now = now, deviceId = deviceId, empty = true)
                    SyncMerge.applyData(st, v.data, now)
                    cleanMembers(obj.opt("members"))?.let { st.members = it }
                    PupCore.touchMember(st, now)
                    st.partner = cleanPartner(obj.opt("partner"))
                    st.hiddenNotes = cleanHiddenNotes(obj.optJSONArray("hiddenNotes"))
                    PupCore.settleRoles(st, now)
                    return LoadStateResult(st, "v2")
                }
                return LoadStateResult(null, "corrupt", v.errors)
            }
            LoadStateResult(null, "corrupt", listOf("Saved data could not be read."))
        } catch (_: Exception) {
            LoadStateResult(null, "corrupt", listOf("Saved data could not be read."))
        }
    }

    fun loadBook(raw: String?, ctx: PupContext): LoadBookResult {
        val obj = if (!raw.isNullOrBlank()) try { JSONObject(raw) } catch (_: Exception) { null } else null
        if (obj == null || obj.optString("format", "") != PupConstants.BOOK_FORMAT) {
            val res = loadState(raw, ctx.now)
            return if (res.state != null) LoadBookResult(SyncMerge.newBook(res.state), res.source)
            else LoadBookResult(null, "corrupt", res.errors)
        }
        val deviceId = obj.opt("deviceId") as? String
        if (deviceId == null || !PupConstants.ID_RE.matches(deviceId)) {
            return LoadBookResult(null, "corrupt", listOf("Saved data could not be read."))
        }
        val book = PupBook(deviceId = deviceId)
        val errors = mutableListOf<String>()
        val orderArr = obj.optJSONArray("order") ?: JSONArray()
        val relsObj = obj.optJSONObject("rels")
        for (i in 0 until orderArr.length()) {
            val id = orderArr.opt(i) as? String ?: continue
            if (!PupConstants.ID_RE.matches(id) || book.rels.containsKey(id) || relsObj == null) continue
            val relJson = relsObj.optJSONObject(id) ?: continue
            val res = loadState(relJson.toString(), ctx.now)
            val st = res.state
            if (st == null || st.deviceId != book.deviceId || SyncMerge.relKey(st) != id) {
                errors.add("The relationship with $id couldn't be read.")
                continue
            }
            book.rels[id] = st
            book.order.add(id)
            if (book.order.size >= PupConstants.MAX_PARTNERS) break
        }
        obj.optJSONObject("solo")?.let { soloObj ->
            val res = loadState(soloObj.toString(), ctx.now)
            if (res.state != null && res.state.deviceId == book.deviceId) {
                if (res.state.partner != null) PupCore.forgetPartner(res.state, ctx.now)
                book.solo = res.state
            }
        }
        if (book.order.isEmpty() && book.solo == null) {
            book.solo = PupCore.createState(now = ctx.now, deviceId = book.deviceId)
        }
        if (book.order.isNotEmpty()) book.solo = null
        return LoadBookResult(book, if (errors.isNotEmpty()) "partial" else "book", errors)
    }
}
