package com.blockbuddy.security

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class MuseCryptoTest {

    @Before
    fun setup() {
        MuseCrypto.clearNonceCacheForTests()
    }

    @Test
    fun validSignaturePassesAndReplayIsRejected() {
        val secret = MuseCrypto.generateSecretHex()
        val nowSec = 1_760_000_000L
        val nonce = "nonce-abc-123"
        val sig = MuseCrypto.sign(secret, "x.com", 10, nowSec, nonce)

        val first = MuseCrypto.verify(secret, "x.com", 10, nowSec, nonce, sig, nowEpochSec = nowSec + 5)
        assertEquals(MuseCrypto.VerificationStatus.VALID, first)

        // Same nonce replayed -> must be rejected
        val replay = MuseCrypto.verify(secret, "x.com", 10, nowSec, nonce, sig, nowEpochSec = nowSec + 6)
        assertEquals(MuseCrypto.VerificationStatus.REPLAYED_NONCE, replay)
    }

    @Test
    fun tamperedPayloadOrExpiredTimestampIsRejected() {
        val secret = MuseCrypto.generateSecretHex()
        val nowSec = 1_760_000_000L
        val sig = MuseCrypto.sign(secret, "x.com", 10, nowSec, "nonce-999999")

        // Tampered duration (10 -> 30)
        val tampered = MuseCrypto.verify(secret, "x.com", 30, nowSec, "nonce-999999", sig, nowEpochSec = nowSec)
        assertEquals(MuseCrypto.VerificationStatus.INVALID_SIGNATURE, tampered)

        // Expired timestamp (> 120s old)
        val expired = MuseCrypto.verify(secret, "x.com", 10, nowSec, "nonce-999999", sig, nowEpochSec = nowSec + 200)
        assertEquals(MuseCrypto.VerificationStatus.EXPIRED_TIMESTAMP, expired)
    }
}
