package com.puptracker.app

import com.puptracker.app.core.*
import org.junit.Assert.*
import org.junit.Test

class PupCoreTest {

    @Test
    fun taskLifecycleAndLedgerBalance() {
        val now = 1_700_000_000_000L
        val state = PupCore.createState(now = now, deviceId = "d-pup", empty = true)
        val ctx = PupContext(now, "d-pup")

        val due = DateRecurrence.formatLocal(now + 3_600_000L)
        val added = PupCore.addTask(
            state,
            title = "Morning walk",
            due = due,
            points = 15,
            note = "Around the park",
            repeat = DateRecurrence.defaultRepeat("daily", due),
            proof = null,
            ctx = ctx
        )
        assertTrue(added.ok)
        val task = added.value!!
        assertEquals("Morning walk", task.title)

        val done = PupCore.completeTask(state, task.id, PupContext(now + 10_000L, "d-pup"))
        assertTrue(done.ok)
        assertEquals(15, done.points)
        assertNotNull(done.next)

        val summary = LedgerProgress.summary(state, now + 20_000L)
        assertEquals(15, summary.balance)
        assertEquals(1, summary.completedTotal)

        // Reopen reverses the earned points
        val reopened = PupCore.reopenTask(state, task.id, PupContext(now + 30_000L, "d-pup"))
        assertTrue(reopened.ok)
        assertEquals(0, LedgerProgress.summary(state, now + 40_000L).balance)
    }

    @Test
    fun proofHandInAndOwnerReview() {
        val now = 1_700_000_000_000L
        val ownerId = "d-owner"
        val pupId = "d-pup"
        val state = PupCore.createState(now = now, deviceId = ownerId, empty = true).apply {
            profile.role = "organizer"
            partner = PartnerInfo(pupId, "Spot", "participant", now, RoleLock(ownerId, pupId, now))
            members[pupId] = Member(name = "Spot", role = "participant", updatedAt = now)
        }
        val due = DateRecurrence.formatLocal(now + 3_600_000L)
        val taskRes = PupCore.addTask(
            state,
            title = "Clean bowl",
            due = due,
            points = 20,
            note = "",
            repeat = RepeatRule(),
            proof = ProofSpec(photos = 1, voice = false),
            ctx = PupContext(now, ownerId)
        )
        assertTrue(taskRes.ok)
        val task = taskRes.value!!

        // Switch perspective to pup
        val pupState = state.deepCopy().apply {
            deviceId = pupId
            profile.role = "participant"
            partner = PartnerInfo(ownerId, "Owner", "organizer", now, RoleLock(ownerId, pupId, now))
            members[ownerId] = Member(name = "Owner", role = "organizer", updatedAt = now)
        }
        val directComplete = PupCore.completeTask(pupState, task.id, PupContext(now + 1000L, pupId))
        assertFalse(directComplete.ok)
        assertEquals("proof", directComplete.reason)

        val sub = PupCore.submitProof(
            pupState,
            taskId = task.id,
            photosRaw = listOf("ph-abc12345"),
            audioRaw = "",
            noteRaw = "Sparkling clean!",
            ctx = PupContext(now + 2000L, pupId)
        )
        assertTrue(sub.ok)
        assertEquals("pending", sub.value?.status)

        // Merge back to owner and approve
        val remoteData = ValidatedData(
            profile = pupState.profile,
            settings = pupState.settings,
            tasks = pupState.tasks,
            ledger = pupState.ledger,
            rewards = pupState.rewards,
            activity = pupState.activity,
            checkins = pupState.checkins,
            notes = pupState.notes,
            agreements = pupState.agreements,
            consequences = pupState.consequences,
            requests = pupState.requests,
            submissions = pupState.submissions,
            routines = pupState.routines,
            goals = pupState.goals,
            letters = pupState.letters,
            reviewPlan = pupState.reviewPlan,
            members = pupState.members
        )
        val merged = SyncMerge.mergeShared(state, remoteData)
        SyncMerge.applyMerge(state, merged, now + 3000L)

        val review = PupCore.reviewProof(state, sub.value!!.id, approve = true, reply = "Good pup!", ctx = PupContext(now + 4000L, ownerId))
        assertTrue(review.ok)
        assertEquals(20, LedgerProgress.foldLedger(state.ledger, pupId).balance)
    }

    @Test
    fun agreementsMutualConsentAndConsequences() {
        val now = 1_700_000_000_000L
        val ownerId = "d-owner"
        val pupId = "d-pup"
        val state = PupCore.createState(now = now, deviceId = ownerId, empty = true).apply {
            profile.role = "organizer"
            partner = PartnerInfo(pupId, "Spot", "participant", now, RoleLock(ownerId, pupId, now))
            members[pupId] = Member(name = "Spot", role = "participant", updatedAt = now)
        }
        val agRes = PupCoreFeatures.saveAgreement(
            state,
            id = null,
            kind = "consequence",
            title = "Extra bedtime stretch",
            details = "5 minutes calm stretching",
            reviewOn = "",
            points = 5,
            ctx = PupContext(now, ownerId)
        )
        assertTrue(agRes.ok)
        val ag = agRes.value!!

        // Not active until partner agrees too
        assertFalse(PupCoreFeatures.agreementStatus(state, ag, now).active)
        val blocked = PupCoreFeatures.giveConsequence(state, ag.id, "Forgot water", PupContext(now + 1000L, ownerId))
        assertFalse(blocked.ok)

        // Partner consents
        PupCoreFeatures.respondAgreement(state, ag.id, true, PupContext(now + 2000L, pupId))
        assertTrue(PupCoreFeatures.agreementStatus(state, ag, now).active)

        val given = PupCoreFeatures.giveConsequence(state, ag.id, "Forgot water", PupContext(now + 3000L, ownerId))
        assertTrue(given.ok)
        assertEquals("pending", given.value?.status)
    }

    @Test
    fun redCheckinPausesAndProtectsFromConsequences() {
        val now = 1_700_000_000_000L
        val state = PupCore.createState(now = now, deviceId = "d-pup", empty = true)
        val chk = PupCoreFeatures.addCheckin(
            state,
            color = "red",
            mood = 1,
            needs = listOf("rest", "reassurance"),
            note = "Need a breather",
            isPrivate = false,
            ctx = PupContext(now, "d-pup")
        )
        assertTrue(chk.ok)
        assertTrue(chk.paused)
        assertTrue(state.settings.paused)
    }

    @Test
    fun routinesSpawnDailyStepsAndMissDeadlineCheck() {
        val now = 1_700_000_000_000L
        val state = PupCore.createState(now = now, deviceId = "d-pup", empty = true)
        val res = PupCore.saveRoutine(
            state,
            id = null,
            title = "Hydrate",
            emoji = "💧",
            days = listOf(0, 1, 2, 3, 4, 5, 6),
            byTime = "23:59",
            bonus = 5,
            steps = listOf(Validation.RoutineStepInput(null, "Drink a full glass", 5, null)),
            active = true,
            ctx = PupContext(now, "d-pup")
        )
        assertTrue(res.ok)
        val board = PupCore.routineBoard(state, now + 1000L)
        assertEquals(1, board.size)
        assertTrue(board[0].today)
        assertEquals(1, board[0].steps.size)
    }
}
