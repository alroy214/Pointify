package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityReportDeliveryException
import com.alroy.pointify.community.ReportDeliveryStatus
import com.alroy.pointify.community.ReportReason
import java.net.URI
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object ReportDeliveryClient {
    private const val Origin = "https://pointify-expert-preview-backup.onrender.com"
    private const val Path = "/api/expert/v2/community/report"
    private const val ResponseLimit = 128

    fun confirm(code: Int, bytes: ByteArray) {
        val status = try {
            require(bytes.size in 1..ResponseLimit)
            val data = JSONObject(bytes.decodeToString())
            require(data.keys().asSequence().toSet() == setOf("status"))
            data.getString("status")
        } catch (_: Exception) {
            throw CommunityReportDeliveryException(ReportDeliveryStatus.UNCONFIRMED)
        }
        when {
            code == 200 && status == "delivered" -> Unit
            code == 202 && status == "pending" ->
                throw CommunityReportDeliveryException(ReportDeliveryStatus.PENDING)
            code in setOf(400, 401) && status in setOf("rejected", "unauthorized") ->
                throw CommunityReportDeliveryException(ReportDeliveryStatus.REJECTED)
            else -> throw CommunityReportDeliveryException(ReportDeliveryStatus.UNCONFIRMED)
        }
    }

    suspend fun submit(markerId: String, reason: ReportReason, token: String) = withContext(Dispatchers.IO) {
        require(markerId.matches(Regex("[A-Za-z0-9_-]{1,200}")))
        require(token.length in 16..8192 && token.none(Char::isWhitespace))
        val body = JSONObject().put("markerId", markerId)
            .put("reason", reason.name.lowercase(Locale.ROOT)).toString().encodeToByteArray()
        require(body.size <= 512)
        val conn = URI.create(Origin + Path).toURL().openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = 8_000
            conn.readTimeout = 30_000
            conn.useCaches = false
            conn.doOutput = true
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            require(conn.contentType?.substringBefore(';') == "application/json")
            val bytes = (if (code >= 400) conn.errorStream else conn.inputStream)?.use { input ->
                val buffer = ByteArray(ResponseLimit + 1)
                var count = 0
                while (count < buffer.size) {
                    val amount = input.read(buffer, count, buffer.size - count)
                    if (amount < 0) break
                    require(amount > 0)
                    count += amount
                }
                buffer.copyOf(count)
            } ?: ByteArray(0)
            confirm(code, bytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: CommunityReportDeliveryException) {
            throw failure
        } catch (_: Exception) {
            throw CommunityReportDeliveryException(ReportDeliveryStatus.UNCONFIRMED)
        } finally {
            conn.disconnect()
        }
    }
}
