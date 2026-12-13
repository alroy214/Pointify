package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.VisibilityWireRequest
import com.alroy.pointify.community.VisibilityWireResponse
import java.io.IOException
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Origin may only come from the eventual signed Preview composition root's exact allowlist.
 * Never pass a recipe, arbitrary URL input or a browser fallback to this client.
 */
internal class PreviewVisibilityHttpsIssuer private constructor(
    private val origin: URI,
    private val open: (URL) -> HttpsURLConnection
) : PreviewPrivacyProofIssuer {
    override suspend fun begin(intent: PreviewPrivacyIntent, firebaseIdToken: String): String? =
        bodyPrefix(intent)?.let { prefix ->
            post("challenge", firebaseIdToken, "$prefix}", CHALLENGE_REPLY)
        }

    override suspend fun finish(
        intent: PreviewPrivacyIntent,
        firebaseIdToken: String,
        challenge: String,
        providerEvidence: String
    ): String? {
        if (!TOKEN.matches(challenge) || !EVIDENCE.matches(providerEvidence)) return null
        val prefix = bodyPrefix(intent) ?: return null
        val body = """$prefix,"challenge":"$challenge","evidence":"$providerEvidence"}"""
        return post("issue", firebaseIdToken, body, TICKET_REPLY)
    }

    private fun bodyPrefix(intent: PreviewPrivacyIntent): String? {
        if (!intent.valid()) return null
        val action = when (intent.operation) {
            PreviewPrivacyOperation.Review -> "review"
            PreviewPrivacyOperation.Hide -> "hide"
            PreviewPrivacyOperation.Restore -> "restore"
        }
        val revision = intent.expectedRevision?.let { "\"$it\"" } ?: "null"
        return """{"action":"$action","expectedRevision":$revision"""
    }

    private suspend fun post(
        operation: String,
        bearer: String,
        body: String,
        reply: Regex
    ): String? {
        val payload = body.toByteArray(Charsets.US_ASCII)
        val ceiling = if (operation == "challenge") 256 else 8448
        if (payload.size !in 1..ceiling) return null
        val raw = send("POST", "$BASE/$operation", payload, bearer, null, MAX_REPLY) { true }
        return raw?.let { reply.matchEntire(it)?.groupValues?.get(1) }
    }

    suspend fun exchangeFinal(
        request: VisibilityWireRequest,
        proof: PreviewPrivacyProofCall,
        current: () -> Boolean
    ): VisibilityWireResponse? {
        if (request.path != BASE || !current()) return null
        val body = request.body
        val intent = when {
            request.method == "GET" && body == null -> PreviewPrivacyIntent(PreviewPrivacyOperation.Review)
            request.method == "POST" && body != null -> {
                val fields = MUTATION.matchEntire(body)?.groupValues ?: return null
                val action = if (fields[1] == "true") PreviewPrivacyOperation.Hide else PreviewPrivacyOperation.Restore
                PreviewPrivacyIntent(action, fields[2]).takeIf { it.valid() } ?: return null
            }
            else -> return null
        }
        val authorization = proof.authorize(intent)?.takeHeaders() ?: return null
        val bearer = authorization["Authorization"]?.removePrefix("Bearer ") ?: return null
        val ticket = authorization["X-Pointify-App-Proof"]?.takeIf(TOKEN::matches) ?: return null
        val bytes = body?.toByteArray(Charsets.US_ASCII)
        val response = send(request.method, BASE, bytes, bearer, ticket, 128, current) ?: return null
        return VisibilityWireResponse(200, "application/json", response)
    }

    private suspend fun send(
        method: String,
        path: String,
        payload: ByteArray?,
        bearer: String,
        ticket: String?,
        maxReply: Int,
        current: () -> Boolean
    ): String? = withContext(Dispatchers.IO) {
        if (!BEARER.matches(bearer) || !current()) return@withContext null
        val connection = try {
            open(origin.resolve(path).toURL())
        } catch (_: IOException) {
            return@withContext null
        } catch (_: SecurityException) {
            return@withContext null
        }
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.allowUserInteraction = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer $bearer")
            ticket?.let { connection.setRequestProperty("X-Pointify-App-Proof", it) }
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("Connection", "close")
            if (payload != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(payload.size)
                connection.setRequestProperty("Content-Type", "application/json")
                if (!current()) return@withContext null
                connection.outputStream.use { it.write(payload) }
            }
            if (!current() || connection.responseCode != 200 || connection.contentType != "application/json") {
                return@withContext null
            }
            val encoding = connection.contentEncoding
            if (encoding != null && !encoding.equals("identity", ignoreCase = true)) return@withContext null
            val length = connection.getHeaderField("Content-Length")?.toIntOrNull() ?: return@withContext null
            if (length !in 1..maxReply) return@withContext null
            val data = ByteArray(length)
            connection.inputStream.use { stream ->
                var read = 0
                while (read < data.size) {
                    val n = stream.read(data, read, data.size - read)
                    if (n <= 0) return@withContext null
                    read += n
                }
                if (stream.read() != -1) return@withContext null
            }
            if (!current() || data.any { it.toInt() !in 0x20..0x7e }) return@withContext null
            String(data, Charsets.US_ASCII)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val BASE = "/v2/community/account/visibility"
        private const val MAX_REPLY = 80
        private val HOST = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+")
        private val BEARER = Regex("[A-Za-z0-9._-]{1,8192}")
        private val TOKEN = Regex("[A-Za-z0-9_-]{43}")
        private val EVIDENCE = Regex("[A-Za-z0-9_-]{1,8192}")
        private val CHALLENGE_REPLY = Regex("""\{"challenge":"([A-Za-z0-9_-]{43})"\}""")
        private val MUTATION = Regex("""\{"hidden":(true|false),"expectedRevision":"(0|[1-9][0-9]{0,18})"\}""")
        private val TICKET_REPLY = Regex("""\{"ticket":"([A-Za-z0-9_-]{43})"\}""")

        fun create(
            explicitlyEnabled: Boolean = false,
            packagedOrigin: URI,
            exactApprovedOrigin: URI,
            open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
        ): PreviewVisibilityHttpsIssuer? {
            if (!explicitlyEnabled || packagedOrigin != exactApprovedOrigin) return null
            val host = packagedOrigin.host ?: return null
            if (packagedOrigin.scheme != "https" || !HOST.matches(host) || host.last().isDigit() ||
                packagedOrigin.rawAuthority != host || packagedOrigin.rawPath !in listOf("", "/") ||
                packagedOrigin.rawQuery != null || packagedOrigin.rawFragment != null
            ) return null
            return PreviewVisibilityHttpsIssuer(packagedOrigin, open)
        }
    }
}
