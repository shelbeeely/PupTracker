package com.puptracker.app.mesh

import com.puptracker.app.crdt.Base64Compat
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Zero-configuration decentralized public relay pool (`wss://:443`) using Nostr NIP-01 / NIP-40 / NIP-42.
 *
 * Designed as an automatic fallback when both paired phones sit behind strict symmetric carrier NATs
 * with no open ports and no third peer device online:
 * - Uses only outbound TLS port 443 (`wss://`).
 * - Publishes under disposable ephemeral secp256k1 keypairs per message.
 * - Indexes envelopes solely by rotating daily blinded HMAC tags (`#t`) so relays cannot infer
 *   partner identities, relationship IDs, or conversation graphs.
 * - Carries strictly AES-256-GCM authenticated ciphertext (`ForwardEnvelope` or `Mailbox.seal`).
 */
class CommunityRelayClient(
    private val allowLoopback: Boolean = false
) {
    data class FetchedPayload(
        val eventId: String,
        val blindedTag: String,
        val createdAtSec: Long,
        val payloadBytes: ByteArray
    )

    data class PublishOutcome(
        val ackedRelays: Int,
        val attemptedRelays: Int,
        val reachedUrls: List<String>,
        val lastError: String = ""
    )

    data class FetchOutcome(
        val items: List<FetchedPayload>,
        val reachableRelays: Int,
        val attemptedRelays: Int,
        val avgLatencyMs: Long,
        val lastError: String = ""
    )

    data class RelayProbeItem(
        val url: String,
        val ok: Boolean,
        val rttMs: Long,
        val error: String = ""
    )

    data class PoolTelemetry(
        val enabled: Boolean = true,
        val relayCount: Int = DEFAULT_RELAYS.size,
        val reachableCount: Int = 0,
        val lastLatencyMs: Long = 0L,
        val lastPollMs: Long = 0L,
        val publishedCount: Int = 0,
        val receivedCount: Int = 0,
        val lastError: String = ""
    )

    private val random = SecureRandom()
    private val exec = Executors.newFixedThreadPool(4)
    private val seenEvents = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    var enabled: Boolean = true
    @Volatile
    var relays: List<String> = DEFAULT_RELAYS
        private set
    @Volatile
    var telemetry: PoolTelemetry = PoolTelemetry()
        private set

    fun updateRelays(urls: List<String>): Pair<List<String>, String> {
        val cleaned = urls.mapNotNull { WssWebSocketClient.validateRelayUrl(it, allowLoopback)?.normalizedUrl }
            .distinct()
            .take(MAX_RELAYS)
        if (urls.any { it.isNotBlank() } && cleaned.isEmpty()) {
            return relays to "Enter valid wss:// relay URLs (for example wss://nos.lol)."
        }
        relays = cleaned.ifEmpty { DEFAULT_RELAYS }
        telemetry = telemetry.copy(relayCount = relays.size)
        return relays to ""
    }

    fun updateEnabled(on: Boolean) {
        enabled = on
        telemetry = telemetry.copy(enabled = on)
    }

    fun publishEncryptedPayload(
        blindedTagHex: String,
        payloadBytes: ByteArray,
        prefix: String = PAYLOAD_PREFIX_ENV,
        timeoutMs: Int = 5500,
        targetAcks: Int = 2
    ): PublishOutcome {
        if (!enabled) return PublishOutcome(0, 0, emptyList(), "Community fallback disabled")
        if (payloadBytes.isEmpty() || payloadBytes.size > MAX_CIPHER_BYTES) {
            return PublishOutcome(0, 0, emptyList(), "Payload size out of bounds")
        }
        val targets = relays.take(MAX_RELAYS)
        if (targets.isEmpty()) return PublishOutcome(0, 0, emptyList(), "No relays configured")

        val nowSec = System.currentTimeMillis() / 1000L
        val expSec = nowSec + DEFAULT_EXPIRATION_SEC
        val content = prefix + Base64Compat.encodeNoPad(payloadBytes)
        val kp = Secp256k1Schnorr.generateKeyPair(random)
        val (eventId, eventJson) = Secp256k1Schnorr.buildSignedNostrEventJson(
            kind = KIND_NOTE,
            tags = listOf(
                listOf("t", blindedTagHex),
                listOf("expiration", expSec.toString())
            ),
            content = content,
            createdAtSec = nowSec,
            keyPair = kp,
            random = random
        )
        kp.privKey32.fill(0)

        val acked = AtomicInteger(0)
        val reached = java.util.Collections.synchronizedList(mutableListOf<String>())
        val lastErr = AtomicReference("")

        val futures = targets.map { url ->
            exec.submit {
                if (acked.get() >= targetAcks) return@submit
                val res = publishSingleRelay(url, eventId, eventJson, timeoutMs)
                if (res.first) {
                    acked.incrementAndGet()
                    reached.add(url)
                } else if (res.second.isNotEmpty()) {
                    lastErr.set(res.second)
                }
            }
        }
        awaitFutures(futures, timeoutMs.toLong() + 1000L)

        val errMsg = lastErr.get()
        telemetry = telemetry.copy(
            enabled = enabled,
            relayCount = targets.size,
            reachableCount = maxOf(reached.size, if (reached.isNotEmpty()) reached.size else telemetry.reachableCount),
            publishedCount = telemetry.publishedCount + if (reached.isNotEmpty()) 1 else 0,
            lastError = if (reached.isNotEmpty()) "" else errMsg
        )
        return PublishOutcome(reached.size, targets.size, reached.toList(), if (reached.isNotEmpty()) "" else errMsg)
    }

    fun fetchByBlindedTags(
        blindedTagsHex: List<String>,
        sinceSec: Long,
        expectedPrefix: String? = null,
        timeoutMs: Int = 5000
    ): FetchOutcome {
        if (!enabled || blindedTagsHex.isEmpty()) {
            return FetchOutcome(emptyList(), 0, 0, 0L)
        }
        val targets = relays.take(MAX_RELAYS)
        val uniqueTags = blindedTagsHex.distinct().take(MAX_QUERY_TAGS)
        val results = java.util.Collections.synchronizedList(mutableListOf<FetchedPayload>())
        val latencies = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val localSeen = ConcurrentHashMap.newKeySet<String>()
        val lastErr = AtomicReference("")

        val futures = targets.map { url ->
            exec.submit {
                val t0 = System.currentTimeMillis()
                val err = fetchSingleRelay(
                    url = url,
                    tags = uniqueTags,
                    sinceSec = sinceSec,
                    expectedPrefix = expectedPrefix,
                    timeoutMs = timeoutMs,
                    onMatch = { item ->
                        if (localSeen.add(item.eventId) && seenEvents.add(item.eventId)) {
                            results.add(item)
                        }
                    }
                )
                if (err == null) {
                    latencies.add(System.currentTimeMillis() - t0)
                } else if (err.isNotEmpty()) {
                    lastErr.set(err)
                }
            }
        }
        awaitFutures(futures, timeoutMs.toLong() + 1200L)

        // Bound memory of seen event cache
        if (seenEvents.size > MAX_SEEN_CACHE) {
            seenEvents.clear()
        }

        val errMsg = lastErr.get()
        val avgMs = if (latencies.isNotEmpty()) latencies.sum() / latencies.size else 0L
        val ordered = results.sortedBy { it.createdAtSec }
        telemetry = telemetry.copy(
            enabled = enabled,
            relayCount = targets.size,
            reachableCount = latencies.size,
            lastLatencyMs = if (avgMs > 0L) avgMs else telemetry.lastLatencyMs,
            lastPollMs = System.currentTimeMillis(),
            receivedCount = telemetry.receivedCount + ordered.size,
            lastError = if (latencies.isNotEmpty()) "" else errMsg
        )
        return FetchOutcome(
            items = ordered,
            reachableRelays = latencies.size,
            attemptedRelays = targets.size,
            avgLatencyMs = avgMs,
            lastError = if (latencies.isNotEmpty()) "" else errMsg
        )
    }

    fun probeRelays(timeoutMs: Int = 4500): List<RelayProbeItem> {
        val targets = relays.take(MAX_RELAYS)
        val out = java.util.Collections.synchronizedList(mutableListOf<RelayProbeItem>())
        val futures = targets.map { url ->
            exec.submit {
                val t0 = System.currentTimeMillis()
                try {
                    WssWebSocketClient.connect(url, timeoutMs, allowLoopback).use { ws ->
                        val subId = "probe-${Secp256k1Schnorr.toHex(ByteArray(4).also { random.nextBytes(it) })}"
                        ws.sendText("[\"REQ\",\"$subId\",{\"kinds\":[1],\"#t\":[\"puptracker-probe-empty\"],\"limit\":1}]")
                        val deadline = System.currentTimeMillis() + timeoutMs
                        var eoseSeen = false
                        while (System.currentTimeMillis() < deadline) {
                            val raw = ws.readText(maxOf(500, (deadline - System.currentTimeMillis()).toInt())) ?: break
                            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: continue
                            when (arr.optString(0)) {
                                "EOSE", "CLOSED", "NOTICE" -> {
                                    eoseSeen = true
                                    break
                                }
                                "AUTH" -> {
                                    sendNip42Auth(ws, url, arr.optString(1))
                                }
                            }
                        }
                        runCatching { ws.sendText("[\"CLOSE\",\"$subId\"]") }
                        val rtt = System.currentTimeMillis() - t0
                        out.add(RelayProbeItem(url, ok = eoseSeen, rttMs = rtt, error = if (eoseSeen) "" else "No EOSE reply"))
                    }
                } catch (e: Exception) {
                    out.add(RelayProbeItem(url, ok = false, rttMs = System.currentTimeMillis() - t0, error = e.message ?: e.javaClass.simpleName))
                }
            }
        }
        awaitFutures(futures, timeoutMs.toLong() + 1000L)
        val okCount = out.count { it.ok }
        val avgRtt = out.filter { it.ok }.map { it.rttMs }.takeIf { it.isNotEmpty() }?.average()?.toLong() ?: 0L
        telemetry = telemetry.copy(
            enabled = enabled,
            relayCount = targets.size,
            reachableCount = okCount,
            lastLatencyMs = if (avgRtt > 0L) avgRtt else telemetry.lastLatencyMs,
            lastPollMs = System.currentTimeMillis(),
            lastError = if (okCount > 0) "" else out.firstOrNull { !it.ok }?.error.orEmpty()
        )
        return out.sortedBy { targets.indexOf(it.url) }
    }

    private fun publishSingleRelay(
        url: String,
        eventId: String,
        eventJson: String,
        timeoutMs: Int
    ): Pair<Boolean, String> {
        return try {
            WssWebSocketClient.connect(url, timeoutMs, allowLoopback).use { ws ->
                ws.sendText("[\"EVENT\",$eventJson]")
                val deadline = System.currentTimeMillis() + timeoutMs
                var authAttempted = false
                var authError = ""
                while (System.currentTimeMillis() < deadline) {
                    val raw = ws.readText(maxOf(400, (deadline - System.currentTimeMillis()).toInt())) ?: break
                    val arr = runCatching { JSONArray(raw) }.getOrNull() ?: continue
                    when (arr.optString(0)) {
                        "OK" -> {
                            if (arr.optString(1) == eventId) {
                                val accepted = arr.optBoolean(2, false)
                                val msg = arr.optString(3, "")
                                if (accepted) return true to ""
                                if (msg.startsWith("auth-required:", ignoreCase = true) && !authAttempted) {
                                    authError = msg
                                } else {
                                    return false to msg.ifEmpty { "Relay rejected event" }
                                }
                            }
                        }
                        "AUTH" -> {
                            val challenge = arr.optString(1)
                            if (challenge.isNotEmpty() && !authAttempted) {
                                authAttempted = true
                                sendNip42Auth(ws, url, challenge)
                                ws.sendText("[\"EVENT\",$eventJson]")
                            }
                        }
                        "NOTICE" -> {
                            return false to arr.optString(1, "Relay notice")
                        }
                    }
                }
                false to authError.ifEmpty { "Timeout waiting for relay OK" }
            }
        } catch (e: Exception) {
            false to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fetchSingleRelay(
        url: String,
        tags: List<String>,
        sinceSec: Long,
        expectedPrefix: String?,
        timeoutMs: Int,
        onMatch: (FetchedPayload) -> Unit
    ): String? {
        return try {
            WssWebSocketClient.connect(url, timeoutMs, allowLoopback).use { ws ->
                val subId = "pup-${Secp256k1Schnorr.toHex(ByteArray(4).also { random.nextBytes(it) })}"
                val filter = JSONObject().apply {
                    put("kinds", JSONArray(listOf(KIND_NOTE)))
                    put("#t", JSONArray(tags))
                    if (sinceSec > 0L) put("since", sinceSec)
                    put("limit", 40)
                }
                fun sendReq() {
                    ws.sendText("[\"REQ\",\"$subId\",$filter]")
                }
                sendReq()

                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val raw = ws.readText(maxOf(400, (deadline - System.currentTimeMillis()).toInt())) ?: break
                    val arr = runCatching { JSONArray(raw) }.getOrNull() ?: continue
                    when (arr.optString(0)) {
                        "EVENT" -> {
                            if (arr.optString(1) != subId) continue
                            val ev = arr.optJSONObject(2) ?: continue
                            val item = parseAndVerifyNostrEvent(ev, tags, expectedPrefix) ?: continue
                            onMatch(item)
                        }
                        "EOSE" -> {
                            if (arr.optString(1) == subId) {
                                runCatching { ws.sendText("[\"CLOSE\",\"$subId\"]") }
                                return null
                            }
                        }
                        "CLOSED" -> {
                            val reason = arr.optString(2, "")
                            if (!reason.startsWith("auth-required:", ignoreCase = true)) {
                                return null
                            }
                        }
                        "AUTH" -> {
                            val challenge = arr.optString(1)
                            if (challenge.isNotEmpty()) {
                                sendNip42Auth(ws, url, challenge)
                                sendReq()
                            }
                        }
                    }
                }
                runCatching { ws.sendText("[\"CLOSE\",\"$subId\"]") }
                null
            }
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun parseAndVerifyNostrEvent(
        ev: JSONObject,
        wantedTags: List<String>,
        expectedPrefix: String?
    ): FetchedPayload? {
        val idHex = ev.optString("id")
        val pubHex = ev.optString("pubkey")
        val sigHex = ev.optString("sig")
        val content = ev.optString("content")
        val createdAt = ev.optLong("created_at", 0L)
        if (idHex.length != 64 || pubHex.length != 64 || sigHex.length != 128 || content.isEmpty()) return null
        if (expectedPrefix != null && !content.startsWith(expectedPrefix)) return null

        val tagsArr = ev.optJSONArray("tags") ?: return null
        val tagsList = ArrayList<List<String>>(tagsArr.length())
        var matchedTag: String? = null
        for (i in 0 until tagsArr.length()) {
            val t = tagsArr.optJSONArray(i) ?: return null
            val row = ArrayList<String>(t.length())
            for (j in 0 until t.length()) {
                row.add(t.optString(j))
            }
            if (matchedTag == null && row.size >= 2 && row[0] == "t" && row[1] in wantedTags) {
                matchedTag = row[1]
            }
            tagsList.add(row)
        }
        val foundTag = matchedTag ?: return null
        val kind = ev.optInt("kind", -1)
        if (kind < 0) return null

        // Verify canonical NIP-01 event hash + BIP-340 Schnorr signature
        val idBytes = Secp256k1Schnorr.fromHex(idHex) ?: return null
        val pubBytes = Secp256k1Schnorr.fromHex(pubHex) ?: return null
        val sigBytes = Secp256k1Schnorr.fromHex(sigHex) ?: return null
        val expectedId = Secp256k1Schnorr.computeEventIdBytes(
            pubHex = pubHex.lowercase(),
            createdAtSec = createdAt,
            kind = kind,
            tags = tagsList,
            content = content
        )
        if (!MessageDigest.isEqual(expectedId, idBytes)) return null
        if (!Secp256k1Schnorr.verifyBip340(pubBytes, idBytes, sigBytes)) return null
        @Suppress("UnnecessaryVariable")
        val finalMatchedTag = foundTag

        val b64 = when {
            content.startsWith(PAYLOAD_PREFIX_ENV) -> content.removePrefix(PAYLOAD_PREFIX_ENV)
            content.startsWith(PAYLOAD_PREFIX_MBOX) -> content.removePrefix(PAYLOAD_PREFIX_MBOX)
            else -> return null
        }
        val rawBytes = runCatching { Base64Compat.decode(b64) }.getOrNull() ?: return null
        if (rawBytes.isEmpty() || rawBytes.size > MAX_CIPHER_BYTES) return null

        return FetchedPayload(
            eventId = idHex,
            blindedTag = finalMatchedTag,
            createdAtSec = createdAt,
            payloadBytes = rawBytes
        )
    }

    private fun sendNip42Auth(ws: WssWebSocketClient, relayUrl: String, challenge: String) {
        if (challenge.isEmpty()) return
        val kp = Secp256k1Schnorr.generateKeyPair(random)
        val (_, authJson) = Secp256k1Schnorr.buildSignedNostrEventJson(
            kind = KIND_AUTH,
            tags = listOf(
                listOf("relay", relayUrl),
                listOf("challenge", challenge)
            ),
            content = "",
            createdAtSec = System.currentTimeMillis() / 1000L,
            keyPair = kp,
            random = random
        )
        kp.privKey32.fill(0)
        runCatching { ws.sendText("[\"AUTH\",$authJson]") }
    }

    private fun awaitFutures(futures: List<Future<*>>, maxWaitMs: Long) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        for (f in futures) {
            val left = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            try {
                f.get(left, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                f.cancel(true)
            }
        }
    }

    fun shutdown() {
        exec.shutdownNow()
    }

    companion object {
        const val KIND_NOTE = 1
        const val KIND_AUTH = 22242
        const val PAYLOAD_PREFIX_ENV = "pupenv1:"
        const val PAYLOAD_PREFIX_MBOX = "pupmb1:"
        const val MAX_RELAYS = 6
        const val MAX_QUERY_TAGS = 32
        const val MAX_CIPHER_BYTES = 128 * 1024
        private const val MAX_SEEN_CACHE = 4096
        private const val DEFAULT_EXPIRATION_SEC = 7L * 86_400L

        val DEFAULT_RELAYS = listOf(
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.primal.net",
            "wss://nostr.mom"
        )

        /**
         * Derives a 32-hex-char daily blinded lookup tag from the relationship's shared secret.
         * Relay operators only see opaque rotating hashes—never partner IDs or relationship keys.
         */
        fun deriveBlindedTag(
            sharedKey: ByteArray,
            scope: String,
            targetId: String,
            dayEpoch: Long = System.currentTimeMillis() / 86_400_000L
        ): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(sharedKey, "HmacSHA256"))
            mac.update("pup-relay-v1|$scope|$dayEpoch|$targetId".toByteArray(StandardCharsets.UTF_8))
            val digest = mac.doFinal()
            return digest.copyOf(16).joinToString("") { "%02x".format(it) }
        }

        fun recentDayTags(
            sharedKey: ByteArray,
            scope: String,
            targetId: String,
            nowMs: Long = System.currentTimeMillis()
        ): List<String> {
            val day = nowMs / 86_400_000L
            return listOf(
                deriveBlindedTag(sharedKey, scope, targetId, day - 1L),
                deriveBlindedTag(sharedKey, scope, targetId, day)
            )
        }
    }
}
