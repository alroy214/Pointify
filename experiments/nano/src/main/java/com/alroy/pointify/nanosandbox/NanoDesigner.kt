package com.alroy.pointify.nanosandbox

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.flow.collect

class NanoDesigner : NanoProvider {
    private val model = Generation.getClient()

    override suspend fun availability(): Availability = when (model.checkStatus()) {
        FeatureStatus.AVAILABLE -> Availability.READY
        FeatureStatus.DOWNLOADABLE -> Availability.DOWNLOADABLE
        FeatureStatus.DOWNLOADING -> Availability.DOWNLOADING
        else -> Availability.UNAVAILABLE
    }

    override suspend fun modelName(): String = model.getBaseModelName()

    override suspend fun download(onProgress: (Long) -> Unit) {
        check(availability() == Availability.DOWNLOADABLE)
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
        check(availability() == Availability.READY)
        val request = generateContentRequest(TextPart(prompt)) {
            temperature = 0.2f
            candidateCount = 1
            maxOutputTokens = 256
        }
        val response = model.generateContent(request)
        return response.candidates.firstOrNull()?.text
    }

    override fun close() = model.close()
}
