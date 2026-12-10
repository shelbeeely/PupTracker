package com.puptracker.app

import com.puptracker.app.crdt.OpKind
import com.puptracker.app.crdt.OpLogEngine
import com.puptracker.app.crdt.PeerIdentity
import com.puptracker.app.mesh.CircuitRelayAndStoreForward
import com.puptracker.app.mesh.MeshCoordinator
import com.puptracker.app.mesh.QrKeyExchange
import com.puptracker.app.mesh.QuicAndNatEngine
import com.puptracker.app.mesh.NatStatus
import com.puptracker.app.sync.ProofFiles
import com.puptracker.app.updates.GitHubReleaseClient
import com.puptracker.app.updates.ReleaseVerifier
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class SecurityHardeningTest {

    @Test
    fun meshRejectsUnpairedOpInjectionAndKeySubstitutedEnvelopes() {
        val local = PeerIdentity.createEphemeral()
        val pairedPartner = PeerIdentity.createEphemeral()
        val attacker = PeerIdentity.createEphemeral()

        val localLog = OpLogEngine(local)
        val localSf = CircuitRelayAndStoreForward(local)
        val partnerLog = OpLogEngine(pairedPartner)
        val attackerLog = OpLogEngine(attacker)

        val pairedKeys = mapOf("dev-partner" to (pairedPartner.peerId to pairedPartner.publicKeyB64))

        // 1. Attacker crafts a valid self-signed OP targeting the paired relationship ID
        val forgedOp = (attackerLog.recordLocalOp(
            relId = "dev-partner",
            authorDeviceId = "dev-partner",
            kind = OpKind.TASK_UPSERT,
            entityId = "task-evil",
            payloadCompact = "title=hacked"
        ) as OpLogEngine.AppendResult.Accepted).op
        val forgedPayload = ("OP|" + OpLogEngine.encodeOpLine(forgedOp)).toByteArray(StandardCharsets.UTF_8)
        assertFalse(
            MeshCoordinator.processIncomingFramePayload(local, localLog, localSf, pairedKeys, forgedPayload)
        )
        assertEquals(0, localLog.stats().totalOps)

        // 2. Attacker seals an ENV using their own key while claiming paired relId
        val attackerSf = CircuitRelayAndStoreForward(attacker)
        val attackerShared = attacker.deriveSharedSecret(local.publicKeyB64)
        val spoofedEnv = attackerSf.sealForPeer(local.peerId, "dev-partner", forgedPayload, attackerShared)
        attackerShared.fill(0)
        val spoofedEnvBytes = ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(spoofedEnv))
            .toByteArray(StandardCharsets.UTF_8)
        assertFalse(
            MeshCoordinator.processIncomingFramePayload(local, localLog, localSf, pairedKeys, spoofedEnvBytes)
        )

        // 3. Valid OP from paired partner succeeds
        val validOp = (partnerLog.recordLocalOp(
            relId = "dev-partner",
            authorDeviceId = "dev-partner",
            kind = OpKind.TASK_UPSERT,
            entityId = "task-ok",
            payloadCompact = "title=walk"
        ) as OpLogEngine.AppendResult.Accepted).op
        val validPayload = ("OP|" + OpLogEngine.encodeOpLine(validOp)).toByteArray(StandardCharsets.UTF_8)
        assertTrue(
            MeshCoordinator.processIncomingFramePayload(local, localLog, localSf, pairedKeys, validPayload)
        )
        assertEquals(1, localLog.stats().totalOps)

        // 4. Relay forwarding rejected when relayHelperEnabled=false or hopsRemaining <= 0
        val thirdParty = PeerIdentity.createEphemeral()
        val partnerSf = CircuitRelayAndStoreForward(pairedPartner)
        val thirdKey = pairedPartner.deriveSharedSecret(thirdParty.publicKeyB64)
        val zeroHopEnv = partnerSf.sealForPeer(thirdParty.peerId, "dev-partner", validPayload, thirdKey, maxHops = 0)
        val validRelayEnv = partnerSf.sealForPeer(thirdParty.peerId, "dev-partner", validPayload, thirdKey, maxHops = 2)
        thirdKey.fill(0)

        localSf.relayHelperEnabled = false
        assertFalse(
            MeshCoordinator.processIncomingFramePayload(
                local,
                localLog,
                localSf,
                pairedKeys,
                ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(validRelayEnv)).toByteArray(StandardCharsets.UTF_8)
            )
        )
        localSf.relayHelperEnabled = true
        assertFalse(
            MeshCoordinator.processIncomingFramePayload(
                local,
                localLog,
                localSf,
                pairedKeys,
                ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(zeroHopEnv)).toByteArray(StandardCharsets.UTF_8)
            )
        )
        assertTrue(
            MeshCoordinator.processIncomingFramePayload(
                local,
                localLog,
                localSf,
                pairedKeys,
                ("ENV|" + CircuitRelayAndStoreForward.encodeEnvelopeLine(validRelayEnv)).toByteArray(StandardCharsets.UTF_8)
            )
        )
    }

    @Test
    fun quicIgnoresUnsolicitedNatProbeRespAndRejectsBadHostPorts() {
        val engine = QuicAndNatEngine { _, _, _ -> }
        assertTrue(engine.start(0))
        try {
            val spoof = QuicAndNatEngine.encodeFrame(
                streamId = 0,
                seq = 99999,
                type = QuicAndNatEngine.TYPE_NAT_PROBE_RESP,
                payload = "203.0.113.55:47392".toByteArray(StandardCharsets.UTF_8)
            )
            DatagramSocket().use { sender ->
                val target = InetSocketAddress(InetAddress.getLoopbackAddress(), engine.localPort)
                sender.send(DatagramPacket(spoof, spoof.size, target))
            }
            Thread.sleep(150)
            assertEquals("", engine.externalEndpoint)
            assertEquals(NatStatus.UNKNOWN, engine.natStatus)
        } finally {
            engine.shutdown()
        }

        assertNull(QuicAndNatEngine.parseNumericHostPort("not-an-ip:47392"))
        assertNull(QuicAndNatEngine.parseNumericHostPort("127.0.0.1:70000"))
        assertNotNull(QuicAndNatEngine.parseNumericHostPort("192.168.1.50:47392"))
        assertNull(QuicAndNatEngine.parseHostPort("user@evil.com:443"))
        assertNull(QuicAndNatEngine.parseHostPort("bad host:47392"))
    }

    @Test
    fun releaseVerificationFailsClosedOnMissingManifestChecksumOrDowngrade() {
        val signer = PeerIdentity.createEphemeral()
        val actualSha = ReleaseVerifier.computeSha256Hex("fake-apk-bytes".toByteArray(StandardCharsets.UTF_8))

        // Missing manifest when trusted public key is configured MUST fail closed
        val missingManifest = ReleaseVerifier.verifyPackageMetadata(
            actualShaHex = actualSha,
            expectedShaRaw = actualSha,
            manifest = null,
            trustedPubKeyB64 = signer.publicKeyB64,
            installedVersionCode = 34L,
            requireChecksum = true
        )
        assertFalse(missingManifest.signaturePassed)

        // Missing SHA-256 checksum when required MUST fail closed
        val missingSha = ReleaseVerifier.verifyPackageMetadata(
            actualShaHex = actualSha,
            expectedShaRaw = "",
            manifest = null,
            trustedPubKeyB64 = "",
            installedVersionCode = 34L,
            requireChecksum = true
        )
        assertFalse(missingSha.checksumPassed)

        // Signed manifest with older versionCode (rollback) MUST fail closed
        val oldManifestBytes = """
            {"version":"2.5.0","versionCode":30,"channel":"stable","publishedAt":"2026-01-01T00:00:00Z",
            "artifacts":[{"platform":"android","fileName":"app.apk","sha256":"$actualSha","sizeBytes":14}]}
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val oldSig = signer.sign(oldManifestBytes)
        val oldManifest = ReleaseVerifier.parseReleaseManifest(oldManifestBytes, oldSig)!!
        val rollbackCheck = ReleaseVerifier.verifyPackageMetadata(
            actualShaHex = actualSha,
            expectedShaRaw = actualSha,
            manifest = oldManifest,
            trustedPubKeyB64 = signer.publicKeyB64,
            installedVersionCode = 34L,
            requireChecksum = true
        )
        assertFalse(rollbackCheck.signaturePassed)

        // APK anti-downgrade helper
        assertFalse(ReleaseVerifier.isAllowedVersionUpgrade(33L, 34L))
        assertFalse(ReleaseVerifier.isAllowedVersionUpgrade(0L, 34L))
        assertTrue(ReleaseVerifier.isAllowedVersionUpgrade(34L, 34L))
        assertTrue(ReleaseVerifier.isAllowedVersionUpgrade(35L, 34L))
    }

    @Test
    fun githubDownloadUrlAllowsOnlyExactGitHubAndAssetCdnHosts() {
        assertTrue(GitHubReleaseClient.isTrustedDownloadUrl(URL("https://api.github.com/repos/a/b/releases")))
        assertTrue(GitHubReleaseClient.isTrustedDownloadUrl(URL("https://objects.githubusercontent.com/github-production-release-asset/1")))
        assertTrue(GitHubReleaseClient.isTrustedDownloadUrl(URL("https://github-production-release-asset-2e65be.s3.amazonaws.com/foo")))

        assertFalse(GitHubReleaseClient.isTrustedDownloadUrl(URL("http://api.github.com/repos/a/b/releases")))
        assertFalse(GitHubReleaseClient.isTrustedDownloadUrl(URL("https://github.com@evil.com/payload.apk")))
        assertFalse(GitHubReleaseClient.isTrustedDownloadUrl(URL("https://evil.amazonaws.com/payload.apk")))
        assertFalse(GitHubReleaseClient.isTrustedDownloadUrl(URL("https://attacker.githubusercontent.com/payload.apk")))
        assertFalse(GitHubReleaseClient.isTrustedDownloadUrl(URL("https://github.com:8443/a/b")))
    }

    @Test
    fun proofFilesRejectPathTraversalOutsideRootDirectory() {
        val tempDir = Files.createTempDirectory("proof-sec-test").toFile()
        try {
            val pf = ProofFiles(tempDir)
            assertFalse(pf.has("../evil"))
            assertFalse(pf.adopt("../evil"))
            assertThrows(IllegalArgumentException::class.java) { pf.file("../evil") }
            assertThrows(IllegalArgumentException::class.java) { pf.scratch("../evil") }

            val validId = "ph-AbCdEf1234"
            val scratch = pf.scratch("au-AbCdEf1234")
            assertEquals(tempDir.canonicalFile, scratch.canonicalFile.parentFile)
            val jpegStub = ByteArray(16).apply {
                this[0] = 0xFF.toByte()
                this[1] = 0xD8.toByte()
            }
            pf.write(validId, jpegStub)
            assertTrue(pf.has(validId))
            assertEquals(tempDir.canonicalFile, pf.file(validId).canonicalFile.parentFile)
            assertEquals(0, File(tempDir.parentFile, "evil").let { if (it.exists()) 1 else 0 })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun qrParserRejectsOversizedPayloadsInvalidDeviceIdsAndInvalidRoles() {
        val alice = PeerIdentity.createEphemeral()
        val now = 1_700_000_000_000L

        val badDev = QrKeyExchange.createSignedUri(
            identity = alice,
            deviceId = "../escape",
            name = "Milo",
            role = "participant",
            addrs = emptyList(),
            nowMs = now
        )
        assertTrue(QrKeyExchange.parseAndVerifyUri(badDev, nowMs = now + 100L, enforceReplayProtection = false) is QrKeyExchange.ParseResult.Invalid)

        val badRole = QrKeyExchange.createSignedUri(
            identity = alice,
            deviceId = "d-alice2",
            name = "Milo",
            role = "admin",
            addrs = emptyList(),
            nowMs = now
        )
        assertTrue(QrKeyExchange.parseAndVerifyUri(badRole, nowMs = now + 100L, enforceReplayProtection = false) is QrKeyExchange.ParseResult.Invalid)

        val oversized = "pupqr1://pair?v=1&pad=" + "a".repeat(5000)
        assertTrue(QrKeyExchange.parseAndVerifyUri(oversized, nowMs = now + 100L) is QrKeyExchange.ParseResult.Invalid)
    }
}
