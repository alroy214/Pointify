package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.ReportAction
import com.alroy.pointify.community.ReportReason
import com.alroy.pointify.community.ReportReceipt
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val REPORT_ROUTE = "https://pointify-expert-preview-backup.onrender.com/" +
    "api/expert/v2/reports/submit"
private const val REPORT_TIMEOUT_MS = 24_000
private const val REPORT_REQUEST_CAP = 512
private const val REPORT_RESPONSE_CAP = 128
private val reportPathSegment = Regex("[A-Za-z0-9_.-]{1,200}")
private val reportStatusWire = Regex("""\s*\{\s*"status"\s*:\s*"([a-z_]+)"\s*}\s*""")

internal suspend fun pinnedReportReceipt(
    viewer: String,
    capturedUid: String,
    capturedVerified: Boolean,
    verifySession: () -> Unit,
    readToken: suspend () -> String,
    post: (String) -> ReportReceipt,
): ReportReceipt {
    require(capturedUid == viewer && capturedVerified)
    verifySession()
    val token = readToken()
    verifySession()
    val receipt = withContext(Dispatchers.IO) {
        verifySession()
        post(token)
    }
    verifySession()
    return receipt
}

internal data class ReportHttpResult(val code: Int, val mime: String?, val body: String)

internal class PreviewReportClient(
    private val transport: (String, String, ByteArray) -> ReportHttpResult = ::postReport
) {
    fun submit(
        token: String,
        designId: String,
        reason: ReportReason,
        action: ReportAction
    ): ReportReceipt {
        require(token.isNotBlank() && token.none(Char::isWhitespace))
        require(reportPathSegment.matches(designId) && designId != "." && designId != "..")
        val body = reportBody(designId, reason, action)
        return try {
            val response = transport(REPORT_ROUTE, token, body)
            decodeReportReceipt(response)
        } catch (_: IOException) {
            ReportReceipt.UNKNOWN
        }
    }
}

private fun reportBody(
    designId: String,
    reason: ReportReason,
    action: ReportAction
): ByteArray {
    val reasonName = reason.name.lowercase(Locale.ROOT)
    val actionName = action.name.lowercase(Locale.ROOT)
    val body = "{\"designId\":\"$designId\",\"reason\":\"$reasonName\",\"action\":\"$actionName\"}"
    return body.toByteArray(Charsets.UTF_8).also { require(it.size in 1..REPORT_REQUEST_CAP) }
}

internal fun decodeReportReceipt(response: ReportHttpResult): ReportReceipt {
    val status = if (response.mime == "application/json" &&
        response.body.toByteArray(Charsets.UTF_8).size in 1..REPORT_RESPONSE_CAP
    ) {
        reportStatusWire.matchEntire(response.body)?.groupValues?.get(1)
    } else {
        null
    }
    return when (response.code to status) {
        200 to "completed" -> ReportReceipt.COMPLETED
        202 to "saved_pending" -> ReportReceipt.SAVED_PENDING
        409 to "existing" -> ReportReceipt.EXISTING
        409 to "waiting", 503 to "waiting" -> ReportReceipt.WAITING
        429 to "retry" -> ReportReceipt.RETRY
        400 to "rejected", 403 to "rejected", 405 to "rejected" -> ReportReceipt.REJECTED
        404 to "missing" -> ReportReceipt.MISSING
        else -> ReportReceipt.UNKNOWN
    }
}

private fun postReport(url: String, token: String, body: ByteArray): ReportHttpResult {
    require(url == REPORT_ROUTE)
    val started = System.nanoTime()
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.connectTimeout = REPORT_TIMEOUT_MS
        connection.readTimeout = REPORT_TIMEOUT_MS
        connection.useCaches = false
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setFixedLengthStreamingMode(body.size)
        connection.outputStream.use { it.write(body) }
        val status = connection.responseCode
        val response = if (status < 400) connection.inputStream else connection.errorStream
        val safe = response?.use { input ->
            if (connection.contentEncoding == null) readReportBody(input, started) else ""
        }
        return ReportHttpResult(status, connection.contentType, safe.orEmpty())
    } finally {
        connection.disconnect()
    }
}

private fun readReportBody(input: InputStream, started: Long): String {
    val bytes = ByteArray(REPORT_RESPONSE_CAP + 1)
    var read = 0
    while (read < bytes.size) {
        val elapsed = (System.nanoTime() - started) / 1_000_000L
        if (elapsed > REPORT_TIMEOUT_MS) throw IOException("Report response timed out")
        val next = input.read(bytes, read, bytes.size - read)
        if (next <= 0) break
        read += next
    }
    return if (read <= REPORT_RESPONSE_CAP) String(bytes, 0, read, Charsets.UTF_8) else ""
}
