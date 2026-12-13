package com.alroy.pointify.community

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.runBlocking

/** Only a synthetic loopback fixture: no hosts, user identity or proof supplied by callers. */
private class FixtureTransport(
    private val endpoint: URI,
    private val bearer: String = "owner-a",
    private val proof: String = "proof-a"
) : VerifiedPreviewVisibilityTransport {
    val attempted = mutableListOf<VisibilityWireRequest>()
    var current = true
    var fail = false
    var sessionCheckFails = false
    var invalidateOnResponse = false

    override fun isCurrentVerifiedPreviewSession(): Boolean {
        if (sessionCheckFails) error("synthetic verifier unavailable")
        return current
    }

    override suspend fun exchange(request: VisibilityWireRequest): VisibilityWireResponse {
        attempted += request
        if (fail) throw IOException("synthetic delivery failure")
        check(request.path == PREVIEW_VISIBILITY_PATH)
        val connection = endpoint.resolve(request.path).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.requestMethod = request.method
            connection.setRequestProperty("Authorization", "Bearer $bearer")
            connection.setRequestProperty("X-Pointify-App-Proof", proof)
            request.body?.let { body ->
                val bytes = body.toByteArray(Charsets.US_ASCII)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.setRequestProperty("Content-Type", request.contentType)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val bytes = (if (status == 200) connection.inputStream else connection.errorStream)
                ?.use { it.readNBytes(129) } ?: byteArrayOf()
            if (invalidateOnResponse) current = false
            return VisibilityWireResponse(status, connection.contentType, bytes.toString(Charsets.US_ASCII))
        } finally {
            connection.disconnect()
        }
    }
}

fun main(args: Array<String>) = runBlocking {
    require(args.size == 1 && args[0].toIntOrNull()?.let { it in 1..65_535 } == true)
    val endpoint = URI("http://127.0.0.1:${args[0]}")
    wireBounds()
    val notCurrent = FixtureTransport(endpoint).apply { current = false }
    check(!PreviewAccountVisibilityGateway(notCurrent).refresh() && notCurrent.attempted.isEmpty())
    check(!PreviewAccountVisibilityGateway(FixtureTransport(endpoint, bearer = "unverified")).refresh())
    check(!PreviewAccountVisibilityGateway(FixtureTransport(endpoint, proof = "proof-b")).refresh())
    val brokenPolicy = FixtureTransport(endpoint).apply { sessionCheckFails = true }
    check(!PreviewAccountVisibilityGateway(brokenPolicy).refresh() && brokenPolicy.attempted.isEmpty())
    val transport = FixtureTransport(endpoint)
    val client = PreviewAccountVisibilityGateway(transport)
    check(client.state.value == CommunityAccountPrivacyState())
    check(client.reauthenticateForDeletion() == null && transport.attempted.isEmpty())
    val visible = CommunityVisibilityReview(false, "0")
    check(client.refresh() && client.state.value.visibility == visible)
    check(transport.attempted.single() == VisibilityWireRequest("GET", PREVIEW_VISIBILITY_PATH))
    check(!client.setCommunityHidden(visible.copy(revision = "1"), true))
    check(client.setCommunityHidden(visible, true))
    check(transport.attempted.last().body == """{"hidden":true,"expectedRevision":"0"}""")
    val hidden = CommunityVisibilityReview(true, "1")
    check(client.state.value.visibility == hidden)
    val competing = PreviewAccountVisibilityGateway(FixtureTransport(endpoint))
    check(competing.refresh() && competing.setCommunityHidden(hidden, false))
    // An actual server revision conflict closes the UI capability. No automatic retry.
    check(!client.setCommunityHidden(hidden, false) && client.state.value.visibility == null)
    check(!client.setCommunityHidden(hidden, false))
    val afterConflict = CommunityVisibilityReview(false, "2")
    check(client.refresh() && client.state.value.visibility == afterConflict)
    transport.fail = true
    check(!client.setCommunityHidden(afterConflict, true))
    check(client.state.value.visibility == null)
    transport.fail = false
    check(client.refresh() && client.state.value.visibility == afterConflict)
    transport.invalidateOnResponse = true
    check(!client.refresh() && client.state.value.visibility == null)
    val lastCount = transport.attempted.size
    transport.current = true
    transport.invalidateOnResponse = false
    check(!client.refresh() && transport.attempted.size == lastCount)
    println("Android visibility wire: exact GET, POST, restore, verification, conflict, I/O and owner-loss checks passed")
}

private fun wireBounds() {
    for (bad in listOf("", "00", "+1", "-1", "1e2", " 1", "٠", "9223372036854775808", "1\"")) {
        check(visibilityMutationRequest(CommunityVisibilityReview(false, bad), true) == null)
    }
    for (bad in listOf(
        """{"hidden":false,"revision":1}""",
        """{"hidden":"false","revision":"1"}""",
        """{"hidden":false,"revision":"01"}""",
        """{"hidden":false,"revision":"1","revision":"2"}""",
        """{"hidden":false,"revision":"1","uid":"fixture"}""",
        """{"hidden":false,"revision":"1"}""".repeat(100)
    )) check(parseVisibilityReview(VisibilityWireResponse(200, "application/json", bad)) == null)
    val valid = """{"hidden":false,"revision":"9223372036854775807"}"""
    check(parseVisibilityReview(VisibilityWireResponse(200, "application/json", valid))?.revision == Long.MAX_VALUE.toString())
    check(parseVisibilityReview(VisibilityWireResponse(503, "application/json", valid)) == null)
    check(parseVisibilityReview(VisibilityWireResponse(200, "text/html", valid)) == null)
}
