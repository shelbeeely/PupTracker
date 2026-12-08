package com.puptracker.app

import com.puptracker.app.crdt.PeerIdentity
import com.puptracker.app.updates.ReleaseChannel
import com.puptracker.app.updates.ReleaseVerifier
import com.puptracker.app.updates.TargetPlatform
import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.StandardCharsets

class ReleaseVerifierTest {

    @Test
    fun checksumAndMultiPlatformManifestSignatureVerifyFailClosed() {
        val signer = PeerIdentity.createEphemeral()
        val otherKey = PeerIdentity.createEphemeral()

        val manifestJson = """
            {
              "version": "2.6.0",
              "versionCode": 40,
              "channel": "stable",
              "publishedAt": "2026-12-08T12:00:00Z",
              "releaseNotes": "Multiplatform release",
              "artifacts": [
                {"platform":"android","fileName":"puptracker-android.apk","sha256":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855","sizeBytes":1024,"minOs":"Android 7.0","rollbackSupported":false},
                {"platform":"windows","fileName":"puptracker-windows-x64.zip","sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","sizeBytes":2048,"minOs":"Windows 10","rollbackSupported":true},
                {"platform":"linux","fileName":"puptracker-linux-x86_64.tar.gz","sha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","sizeBytes":3072,"minOs":"Linux x86_64","rollbackSupported":true}
              ]
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val validSig = signer.sign(manifestJson)
        val parsed = ReleaseVerifier.parseReleaseManifest(manifestJson, validSig)
        assertNotNull(parsed)
        assertEquals("2.6.0", parsed!!.version)
        assertEquals(3, parsed.artifacts.size)
        assertTrue(parsed.artifacts.first { it.platform == TargetPlatform.WINDOWS }.rollbackSupported)

        // Valid signature passes
        assertTrue(ReleaseVerifier.verifyManifestSignature(manifestJson, validSig, signer.publicKeyB64))
        // Wrong key fails
        assertFalse(ReleaseVerifier.verifyManifestSignature(manifestJson, validSig, otherKey.publicKeyB64))
        // Blank signature fails closed
        assertFalse(ReleaseVerifier.verifyManifestSignature(manifestJson, "", signer.publicKeyB64))
        // Tampered manifest fails
        val tampered = manifestJson.copyOf().also { it[it.indexOf('0'.code.toByte())] = '9'.code.toByte() }
        assertFalse(ReleaseVerifier.verifyManifestSignature(tampered, validSig, signer.publicKeyB64))

        // SHA-256 verification matches and rejects mismatches
        val emptySha = ReleaseVerifier.computeSha256Hex(ByteArray(0))
        assertTrue(ReleaseVerifier.verifySha256(emptySha, "$emptySha  puptracker-android.apk"))
        assertFalse(ReleaseVerifier.verifySha256(emptySha, "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"))
    }

    @Test
    fun versionOrderingAndChannelMatchingWorkAcrossChannels() {
        assertTrue(ReleaseVerifier.isNewerVersion("v2.6.0", "2.5.11"))
        assertTrue(ReleaseVerifier.isNewerVersion("2.5.12-beta.1", "2.5.11"))
        assertFalse(ReleaseVerifier.isNewerVersion("v2.5.11", "2.5.11"))
        assertFalse(ReleaseVerifier.isNewerVersion("v2.5.10", "2.5.11"))

        assertTrue(ReleaseVerifier.matchesChannel("v2.6.0", prerelease = false, ReleaseChannel.STABLE))
        assertFalse(ReleaseVerifier.matchesChannel("v2.6.0-beta.1", prerelease = true, ReleaseChannel.STABLE))
        assertTrue(ReleaseVerifier.matchesChannel("v2.6.0-beta.1", prerelease = true, ReleaseChannel.BETA))
        assertFalse(ReleaseVerifier.matchesChannel("dev-20261208", prerelease = true, ReleaseChannel.BETA))
        assertTrue(ReleaseVerifier.matchesChannel("dev-20261208", prerelease = true, ReleaseChannel.DEV))
    }
}
