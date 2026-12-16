package com.alroy.pointify.designer

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.flow.collect

/** SDK boundary: no cloud inference, account, persistence or native pointer operations. */
internal class NanoDesignerProvider : DesignerProvider {
    private val model = Generation.getClient()

    override suspend fun availability(): DesignerAvailability = when (model.checkStatus()) {
        FeatureStatus.AVAILABLE -> DesignerAvailability.READY
        FeatureStatus.DOWNLOADABLE -> DesignerAvailability.DOWNLOADABLE
        FeatureStatus.DOWNLOADING -> DesignerAvailability.DOWNLOADING
        else -> DesignerAvailability.UNAVAILABLE
    }

    override suspend fun download(onProgress: (Long) -> Unit) {
        check(availability() == DesignerAvailability.DOWNLOADABLE)
        model.download().collect { status ->
            when (status) {
                is DownloadStatus.DownloadStarted -> onProgress(0)
                is DownloadStatus.DownloadProgress -> onProgress(status.totalBytesDownloaded)
                is DownloadStatus.DownloadFailed -> throw status.e
                DownloadStatus.DownloadCompleted -> Unit
            }
        }
    }

    override suspend fun generate(prompt: String): String? {
        check(availability() == DesignerAvailability.READY)
        val request = generateContentRequest(TextPart(prompt)) {
            temperature = TEMPERATURE
            candidateCount = 1
            maxOutputTokens = MAX_OUTPUT_TOKENS
        }
        return model.generateContent(request).candidates.firstOrNull()?.text
    }

    override fun close() = model.close()

    private companion object {
        const val TEMPERATURE = 0.2f
        const val MAX_OUTPUT_TOKENS = 256
    }
}
