package com.puptracker.app

import com.puptracker.app.core.Agreement
import com.puptracker.app.core.Consent
import com.puptracker.app.core.Member
import com.puptracker.app.core.PupCore
import com.puptracker.app.crdt.ContentAddressedMedia
import com.puptracker.app.crdt.HlcTimestamp
import com.puptracker.app.crdt.OpKind
import com.puptracker.app.crdt.OpLogEngine
import com.puptracker.app.crdt.PeerIdentity
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.SecureRandom

class CrdtAndOpLogTest {

    @Test
    fun peerIdentityDerivesConsistentPeerIdAndMatchingSas() {
        val alice = PeerIdentity.createEphemeral()
        val bob = PeerIdentity.createEphemeral()

        assertTrue(alice.peerId.isNotEmpty())
        assertEquals(alice.peerId, PeerIdentity.derivePeerIdFromB64(alice.publicKeyB64))
        assertNotEquals(alice.peerId, bob.peerId)

        val secretA = alice.deriveSharedSecret(bob.publicKeyB64)
        val secretB = bob.deriveSharedSecret(alice.publicKeyB64)
        assertArrayEquals(secretA, secretB)

        val sasA = alice.deriveSasCode(bob.peerId, secretA)
        val sasB = bob.deriveSasCode(alice.peerId, secretB)
        assertEquals(6, sasA.length)
        assertEquals(sasA, sasB)
    }

    @Test
    fun opLogVerifiesSignaturesAndDeduplicatesTransactions() {
        val alice = PeerIdentity.createEphemeral()
        val bob = PeerIdentity.createEphemeral()
        val aliceLog = OpLogEngine(alice)
        val bobLog = OpLogEngine(bob)

        val accepted = aliceLog.recordLocalOp(
            relId = "rel-1",
            authorDeviceId = "dev-alice",
            kind = OpKind.TASK_COMPLETE,
            entityId = "task-1",
            payloadCompact = "pts=5",
            txId = "tx-unique-1",
            nowMs = 1_700_000_000_000L
        ) as OpLogEngine.AppendResult.Accepted

        // Duplicate local transaction is deduplicated cleanly
        val dupLocal = aliceLog.recordLocalOp(
            relId = "rel-1",
            authorDeviceId = "dev-alice",
            kind = OpKind.TASK_COMPLETE,
            entityId = "task-1",
            payloadCompact = "pts=5",
            txId = "tx-unique-1",
            nowMs = 1_700_000_000_005L
        ) as OpLogEngine.AppendResult.Accepted
        assertTrue(dupLocal.deduplicated)
        assertEquals(1, aliceLog.stats().totalOps)

        // Bob accepts Alice's genuine op
        val remoteOk = bobLog.applyRemoteOp(
            op = accepted.op,
            expectedPeerPubKeyB64 = alice.publicKeyB64,
            allowedDeviceIds = setOf("dev-alice", "dev-bob")
        )
        assertTrue(remoteOk is OpLogEngine.AppendResult.Accepted)

        // Duplicate remote replay is ignored
        val replay = bobLog.applyRemoteOp(accepted.op, alice.publicKeyB64)
        assertTrue(replay is OpLogEngine.AppendResult.Accepted && replay.deduplicated)

        // Tampered payload is rejected cleanly
        val forged = accepted.op.copy(opId = "op-forged", txId = "tx-forged", payloadCompact = "pts=999")
        val rejected = bobLog.applyRemoteOp(forged, alice.publicKeyB64)
        assertTrue(rejected is OpLogEngine.AppendResult.Rejected)

        // Wrong relationship member is rejected
        val unauthOp = (aliceLog.recordLocalOp("rel-1", "dev-intruder", OpKind.TASK_UPSERT, "t-2", "x=1")
            as OpLogEngine.AppendResult.Accepted).op
        val rejectedMember = bobLog.applyRemoteOp(unauthOp, alice.publicKeyB64, allowedDeviceIds = setOf("dev-alice", "dev-bob"))
        assertTrue(rejectedMember is OpLogEngine.AppendResult.Rejected)
        assertTrue(aliceLog.verifyChainIntegrity())
    }

    @Test
    fun pauseAndConsentWithdrawalTakeStrictPriorityOverConcurrentEdits() {
        val alice = PeerIdentity.createEphemeral()
        val bob = PeerIdentity.createEphemeral()
        val merger = OpLogEngine(alice)
        val sameWall = 1_700_000_500_000L

        val state = PupCore.createState(now = sameWall, deviceId = "dev-alice")
        state.members["dev-bob"] = Member(name = "Bob", role = "participant", updatedAt = sameWall)
        state.agreements.add(
            Agreement(
                id = "agr-1",
                kind = "rule",
                title = "Quiet bedtimes",
                updatedAt = sameWall,
                consents = mutableMapOf("dev-bob" to Consent(v = 10L, yes = true, at = sameWall))
            )
        )

        // Bob concurrently resumes & votes yes=true at version 10, AND calls pause=true & withdraws consent yes=false at same wall/version
        val resumeOp = OpLogEngine(bob).recordLocalOp(
            relId = "rel-1",
            authorDeviceId = "dev-bob",
            kind = OpKind.PAUSE_SET,
            entityId = "dev-bob",
            payloadCompact = "paused=false;at=$sameWall",
            nowMs = sameWall
        ) as OpLogEngine.AppendResult.Accepted

        val pauseOp = OpLogEngine(bob).recordLocalOp(
            relId = "rel-1",
            authorDeviceId = "dev-bob",
            kind = OpKind.PAUSE_SET,
            entityId = "dev-bob",
            payloadCompact = "paused=true;at=$sameWall",
            nowMs = sameWall
        ) as OpLogEngine.AppendResult.Accepted

        val yesOp = OpLogEngine(bob).recordConsentVote("rel-1", "agr-1", "dev-bob", 10L, true, sameWall)
        val withdrawOp = OpLogEngine(bob).recordConsentVote("rel-1", "agr-1", "dev-bob", 10L, false, sameWall)

        // Apply resume + yes first, then pause + withdrawal
        merger.applyRemoteOp(resumeOp.op)
        merger.applyRemoteOp(yesOp)
        merger.applyRemoteOp(pauseOp.op)
        merger.applyRemoteOp(withdrawOp)

        val changed = merger.enforcePriorityInvariants(state, "rel-1", sameWall + 10)
        assertTrue(changed)
        assertTrue(state.members["dev-bob"]?.paused == true)
        assertFalse(state.agreements[0].consents["dev-bob"]!!.yes)
    }

    @Test
    fun contentAddressedMediaEncryptsAndVerifiesIntegrity() {
        val dir = Files.createTempDirectory("pup-cas-test").toFile()
        try {
            val cas = ContentAddressedMedia(dir)
            val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val plaintext = "Secret encrypted photo bytes".toByteArray(StandardCharsets.UTF_8)

            val block = cas.putEncrypted(plaintext, key)
            assertTrue(ContentAddressedMedia.CID_REGEX.matches(block.cid))
            assertArrayEquals(plaintext, cas.getDecrypted(block.cid, key))

            // Tamper encrypted ciphertext byte -> fails GCM + CID verification
            val f = File(dir, block.cid)
            val corrupted = f.readBytes()
            corrupted[corrupted.size - 1] = (corrupted[corrupted.size - 1].toInt() xor 0xFF).toByte()
            f.writeBytes(corrupted)
            assertNull(cas.getDecrypted(block.cid, key))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun hlcComparisonIsTotalAndMonotonic() {
        val a = HlcTimestamp(1000L, 0, "peerA")
        val b = a.nextLocal(1000L)
        val c = b.mergeRemote(HlcTimestamp(1200L, 4, "peerB"), 1100L)
        assertTrue(b > a)
        assertTrue(c > b)
        assertEquals(1200L, c.wallMs)
        assertEquals(5, c.counter)
    }
}
