package com.alroy.pointify.community

import com.alroy.pointify.community.firebase.PreviewChallengeAttestor
import com.alroy.pointify.community.firebase.PreviewPrivacyBinding
import com.alroy.pointify.community.firebase.PreviewPrivacyIntent
import com.alroy.pointify.community.firebase.PreviewPrivacyOperation
import com.alroy.pointify.community.firebase.PreviewPrivacyProofCall
import com.alroy.pointify.community.firebase.PreviewPrivacyProofIssuer
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking

private const val DEMO_PREFIX = "/__pointify_native_proof_fixture__/"
private val hidden0 = CommunityVisibilityReview(false, "0")
private val hidden1 = CommunityVisibilityReview(true, "1")
private val visible2 = CommunityVisibilityReview(false, "2")
private val hide = PreviewPrivacyIntent(PreviewPrivacyOperation.Hide, "0")
private val restore = PreviewPrivacyIntent(PreviewPrivacyOperation.Restore, "1")
private val review = PreviewPrivacyIntent(PreviewPrivacyOperation.Review)

private class LocalHttp(port: Int) {
    private val endpoint = URI("http://127.0.0.1:$port")
    fun send(path: String, method: String, headers: Map<String, String>, type: String? = null, body: String? = null): VisibilityWireResponse {
        require(path in setOf(PREVIEW_VISIBILITY_PATH, DEMO_PREFIX + "challenge", DEMO_PREFIX + "ticket"))
        val conn = endpoint.resolve(path).toURL().openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 3_000
            conn.readTimeout = 5_000
            conn.requestMethod = method
            headers.forEach(conn::setRequestProperty)
            if (body != null) {
                val bytes = body.toByteArray(Charsets.US_ASCII)
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.setRequestProperty("Content-Type", type)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            val wire = (if (status == 200) conn.inputStream else conn.errorStream)
                ?.use { it.readNBytes(129).toString(Charsets.US_ASCII) }.orEmpty()
            return VisibilityWireResponse(status, conn.contentType, wire)
        } finally {
            conn.disconnect()
        }
    }
}

private fun signDemoNonce(challenge: String): String {
    val key = "never-a-provider-credential-pointify-joined-fixture".toByteArray(Charsets.US_ASCII)
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    val stamp = mac.doFinal(challenge.toByteArray(Charsets.US_ASCII))
    return "fixture-v1." + stamp.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
}

private class TestNativeClient(private val http: LocalHttp) : PreviewPrivacyProofIssuer, VerifiedPreviewVisibilityTransport {
    var binding: PreviewPrivacyBinding? = PreviewPrivacyBinding { "owner-a" }
    var beforeProof: ((String) -> Unit)? = null
    var proofAttempts = 0
    var raceFirstHide = false
    val sent = mutableListOf<Pair<VisibilityWireRequest, Map<String, String>>>()
    private val attestor = PreviewChallengeAttestor { challenge ->
        proofAttempts++
        signDemoNonce(challenge)
    }
    private val coordinator = PreviewPrivacyProofCall({ binding }, true, this, attestor)
    val gateway = PreviewAccountVisibilityGateway(this)

    override fun isCurrentVerifiedPreviewSession() = binding != null

    private fun handshake(route: String, intent: PreviewPrivacyIntent, token: String, extra: String): VisibilityWireResponse {
        val values = "action=${intent.operation.name.lowercase(Locale.ROOT)}&revision=${intent.expectedRevision.orEmpty()}$extra"
        return http.send(DEMO_PREFIX + route, "POST", mapOf("Authorization" to "Bearer $token"),
            "application/x-www-form-urlencoded", values)
    }

    override suspend fun begin(intent: PreviewPrivacyIntent, firebaseIdToken: String): String? {
        val response = handshake("challenge", intent, firebaseIdToken, "")
        if (response.status != 200) return null
        beforeProof?.invoke(response.body)
        return response.body
    }

    override suspend fun finish(intent: PreviewPrivacyIntent, firebaseIdToken: String, challenge: String, providerEvidence: String): String? =
        handshake("ticket", intent, firebaseIdToken, "&challenge=$challenge&evidence=$providerEvidence")
            .takeIf { it.status == 200 }?.body

    suspend fun proof(intent: PreviewPrivacyIntent): Map<String, String>? =
        coordinator.authorize(intent)?.takeHeaders()

    override suspend fun exchange(request: VisibilityWireRequest): VisibilityWireResponse {
        val intent = if (request.method == "GET") review else describeMutation(request)
        val headers = proof(intent) ?: return VisibilityWireResponse(403, "application/json", "")
        sent += request to headers
        if (raceFirstHide && intent == hide) {
            // One explicitly approved request, duplicated only by the fixture to model transport replay.
            raceFirstHide = false
            return coroutineScope {
                val one = async(Dispatchers.IO) { raw(request, headers) }
                val two = async(Dispatchers.IO) { raw(request, headers) }
                val results = listOf(one.await(), two.await())
                check(results.map { it.status }.sorted() == listOf(200, 403))
                results.single { it.status == 200 }
            }
        }
        return raw(request, headers)
    }

    fun raw(request: VisibilityWireRequest, headers: Map<String, String>): VisibilityWireResponse =
        http.send(request.path, request.method, headers, request.contentType, request.body)

    private fun describeMutation(request: VisibilityWireRequest): PreviewPrivacyIntent {
        val encoded = checkNotNull(request.body)
        val match = checkNotNull(Regex("""\{"hidden":(false|true),"expectedRevision":"([0-9]+)"\}""").matchEntire(encoded))
        return PreviewPrivacyIntent(
            if (match.groupValues[1] == "true") PreviewPrivacyOperation.Hide else PreviewPrivacyOperation.Restore,
            match.groupValues[2],
        )
    }
}

fun main(args: Array<String>) = runBlocking {
    val port = args.single().toInt()
    require(port in 1..65535)
    val http = LocalHttp(port)
    val client = TestNativeClient(http)
    val poisonedNonce = checkNotNull(client.begin(hide, "owner-a"))
    check(client.finish(hide, "owner-a", poisonedNonce, "not-a-signed-provider-response") == null)
    check(client.finish(hide, "owner-a", poisonedNonce, signDemoNonce(poisonedNonce)) == null)

    val changedAccount = TestNativeClient(http)
    changedAccount.beforeProof = { changedAccount.binding = PreviewPrivacyBinding { "owner-b" } }
    check(!changedAccount.gateway.refresh() && changedAccount.sent.isEmpty() && changedAccount.proofAttempts == 0)

    val hide0 = checkNotNull(visibilityMutationRequest(hidden0, true))
    val restore1 = checkNotNull(visibilityMutationRequest(hidden1, false))
    val pending = checkNotNull(client.proof(hide))
    check(client.raw(hide0, pending + ("Authorization" to "Bearer owner-a-refreshed")).status == 403)
    check(client.raw(hide0, pending + ("Authorization" to "Bearer owner-b")).status == 403)
    check(client.raw(hide0, pending + ("Authorization" to "Bearer unverified")).status == 403)
    check(client.raw(restore1, pending).status == 403)
    val wrongRevision = checkNotNull(visibilityMutationRequest(hidden0.copy(revision = "1"), true))
    check(client.raw(wrongRevision, pending).status == 403)
    val unbounded = hide0.copy(body = """{"hidden":true,"expectedRevision":"0","uid":"owner-b"}""")
    check(client.raw(unbounded, pending).status == 400)
    // Exact #188 closes on missing independent verifiers, storage readiness, or transaction attribution.
    check(client.raw(hide0, pending + ("X-Pointify-Test-Fixture" to "missing-verifier")).status == 503)
    check(client.raw(hide0, pending + ("X-Pointify-Test-Fixture" to "missing-app-verifier")).status == 503)
    check(client.raw(hide0, pending + ("X-Pointify-Test-Fixture" to "storage-unready")).status == 503)
    check(client.raw(hide0, pending + ("X-Pointify-Test-Fixture" to "no-attribution")).status == 409)


    check(client.gateway.refresh() && client.gateway.state.value.visibility == hidden0)
    client.raceFirstHide = true
    check(client.gateway.setCommunityHidden(hidden0, true))
    check(client.gateway.state.value.visibility == hidden1)
    val capturedHide = client.sent.last()
    check(client.raw(capturedHide.first, capturedHide.second).status == 403)

    // Ticket is scoped correctly for this request, so #182 accepts it, but the real CAS rejects its stale revision.
    check(client.raw(hide0, pending).status == 409)
    check(client.raw(hide0, pending).status == 409) // Firestore rolled back both consumption and mutation.
    check(client.gateway.setCommunityHidden(hidden1, false))
    check(client.gateway.state.value.visibility == visible2)
    val capturedRestore = client.sent.last()
    check(client.raw(capturedRestore.first, capturedRestore.second).status == 403)
    check(client.gateway.refresh() && client.gateway.state.value.visibility == visible2)
    println("Exact Kotlin proof+gateway rejected forged evidence, wrong/replaced account, scope mismatch and concurrent replay; approved Hide→Restore succeeded")
}
