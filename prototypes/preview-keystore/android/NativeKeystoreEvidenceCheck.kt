package com.alroy.pointify.community.firebase

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

private class Fixture(private val mode: String) : AttemptKeys {
    val events = mutableListOf<String>()
    override fun createHardwareSigningKey(alias: String, challenge: ByteArray): List<ByteArray>? {
        check(alias == "one-attempt")
        check(challenge.decodeToString() == "A".repeat(43))
        events += "create"
        return when (mode) {
            "software" -> null
            "partial" -> error("provider failed after partial creation")
            "oversized" -> List(3) { ByteArray(3000) }
            else -> List(3) { i -> byteArrayOf((i + 1).toByte()) }
        }
    }

    override fun sign(alias: String, bytes: ByteArray): ByteArray? {
        check(alias == "one-attempt")
        check(bytes.decodeToString() == "pointify-preview-keystore-possession-v1\u0000" + "A".repeat(43))
        events += "sign"
        return when (mode) {
            "cancel" -> throw CancellationException("fixture")
            "bad" -> ByteArray(73)
            else -> ByteArray(8) { 4 }
        }
    }

    override fun remove(alias: String): Boolean {
        check(alias == "one-attempt")
        events += "remove"
        if (mode == "cancel") error("cleanup reports provider failure too")
        return mode != "cannot-remove"
    }
}

fun main() = runBlocking {
    val nonce = "A".repeat(43)
    val successful = Fixture("success")
    val evidence = checkNotNull(NativeKeystoreEvidence(successful) { "one-attempt" }.attest(nonce))
    check(successful.events == listOf("create", "sign", "remove"))
    DataInputStream(ByteArrayInputStream(Base64.getUrlDecoder().decode(evidence))).use {
        check(it.readUnsignedByte() == 1)
        check(it.readUnsignedByte() == 3)
        for (index in 1..3) {
            check(it.readUnsignedShort() == 1)
            check(it.readUnsignedByte() == index)
        }
        check(it.readUnsignedShort() == 8)
        check(it.readNBytes(8).contentEquals(ByteArray(8) { 4 }))
        check(it.read() == -1)
    }
    for (mode in listOf("software", "oversized", "partial", "bad", "cannot-remove")) {
        val fixture = Fixture(mode)
        check(NativeKeystoreEvidence(fixture) { "one-attempt" }.attest(nonce) == null)
        val expected = if (mode == "bad" || mode == "cannot-remove") {
            listOf("create", "sign", "remove")
        } else {
            listOf("create", "remove")
        }
        check(fixture.events == expected)
    }
    val cancelled = Fixture("cancel")
    try {
        NativeKeystoreEvidence(cancelled) { "one-attempt" }.attest(nonce)
        error("cancellation swallowed")
    } catch (error: CancellationException) {
        check(error.message == "fixture")
        check(cancelled.events == listOf("create", "sign", "remove"))
    }
    val invalid = Fixture("invalid")
    check(NativeKeystoreEvidence(invalid) { error("invalid must not reach alias allocation") }.attest("invalid") == null)
    check(invalid.events.isEmpty())

    // Exact #183 native sequencing. The output is passed only as provider evidence to the synthetic issuer.
    val account = PreviewPrivacyBinding { "owner-session" }
    val action = PreviewPrivacyIntent(PreviewPrivacyOperation.Hide, "7")
    var requests = 0
    val issuer = object : PreviewPrivacyProofIssuer {
        override suspend fun begin(intent: PreviewPrivacyIntent, firebaseIdToken: String): String? {
            check(intent == action && firebaseIdToken == "owner-session")
            requests++
            return nonce
        }

        override suspend fun finish(
            intent: PreviewPrivacyIntent,
            firebaseIdToken: String,
            challenge: String,
            providerEvidence: String,
        ): String? {
            check(intent == action && firebaseIdToken == "owner-session" && challenge == nonce)
            check(providerEvidence == evidence)
            requests++
            return "single-use-ticket"
        }
    }
    val unchecked = PreviewPrivacyProofCall({ account }, issuer = issuer, attestor = NativeKeystoreEvidence(successful) { "one-attempt" })
    check(unchecked.authorize(action) == null && requests == 0)
    val coordinator = PreviewPrivacyProofCall({ account }, true, issuer, NativeKeystoreEvidence(successful) { "one-attempt" })
    val authorization = checkNotNull(coordinator.authorize(action))
    check(requests == 2)
    check(authorization.takeHeaders() == mapOf("Authorization" to "Bearer owner-session", "X-Pointify-App-Proof" to "single-use-ticket"))
    check(authorization.takeHeaders() == null)
    println("PASS native acquisition boundary, bounded envelope, cleanup, cancellation and #183 default-off sequencing (synthetic only)")
}
