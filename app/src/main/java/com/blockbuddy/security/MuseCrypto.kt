package com.blockbuddy.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Cryptographic authentication for external AI assistants (like Muse) requesting temporary unlocks.
 *
 * Uses HMAC-SHA256 over "$normalizedTarget|$durationMinutes|$timestampSec|$nonce"
 * with a ±120s timestamp window and bounded nonce replay cache.
 */
object MuseCrypto {

    private const val HMAC_ALGO = "HmacSHA256"
    private const val MAX_SKEW_SECONDS = 120L
    private const val MAX_SEEN_NONCES = 500

    private val seenNonces: MutableSet<String> = Collections.synchronizedSet(
        LinkedHashSet<String>()
    )

    fun generateSecretHex(bytes: Int = 32): String {
        val buf = ByteArray(bytes)
        SecureRandom().nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    fun canonicalPayload(
        target: String,
        durationMinutes: Int,
        timestampSec: Long,
        nonce: String
    ): String {
        val cleanTarget = target.trim().lowercase(Locale.ROOT)
        val cleanNonce = nonce.trim()
        return "$cleanTarget|$durationMinutes|$timestampSec|$cleanNonce"
    }

    fun sign(
        secretHex: String,
        target: String,
        durationMinutes: Int,
        timestampSec: Long,
        nonce: String
    ): String {
        val payload = canonicalPayload(target, durationMinutes, timestampSec, nonce)
        val mac = Mac.getInstance(HMAC_ALGO)
        mac.init(SecretKeySpec(secretHex.toByteArray(Charsets.UTF_8), HMAC_ALGO))
        val raw = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        return raw.joinToString("") { "%02x".format(it) }
    }

    enum class VerificationStatus {
        VALID,
        INVALID_SIGNATURE,
        EXPIRED_TIMESTAMP,
        REPLAYED_NONCE
    }

    fun verify(
        secretHex: String,
        target: String,
        durationMinutes: Int,
        timestampSec: Long,
        nonce: String,
        signatureHex: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): VerificationStatus {
        if (abs(nowEpochSec - timestampSec) > MAX_SKEW_SECONDS) {
            return VerificationStatus.EXPIRED_TIMESTAMP
        }

        val cleanNonce = nonce.trim()
        if (cleanNonce.length < 6) {
            return VerificationStatus.INVALID_SIGNATURE
        }

        val expected = sign(secretHex, target, durationMinutes, timestampSec, cleanNonce)
        val expectedBytes = expected.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)
        val actualBytes = signatureHex.trim().lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)

        if (!MessageDigest.isEqual(expectedBytes, actualBytes)) {
            return VerificationStatus.INVALID_SIGNATURE
        }

        synchronized(seenNonces) {
            if (!seenNonces.add(cleanNonce)) {
                return VerificationStatus.REPLAYED_NONCE
            }
            if (seenNonces.size > MAX_SEEN_NONCES) {
                val first = seenNonces.iterator().next()
                seenNonces.remove(first)
            }
        }

        return VerificationStatus.VALID
    }

    fun clearNonceCacheForTests() {
        seenNonces.clear()
    }
}
