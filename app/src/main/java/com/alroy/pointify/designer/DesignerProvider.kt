package com.alroy.pointify.designer

internal enum class DesignerAvailability { READY, DOWNLOADABLE, DOWNLOADING, UNAVAILABLE }

internal interface DesignerProvider : AutoCloseable {
    val guided: Boolean get() = false
    val allowsNoCandidate: Boolean get() = guided

    suspend fun availability(): DesignerAvailability
    suspend fun download(onProgress: (Long) -> Unit)
    suspend fun generate(prompt: String): String?
    suspend fun expertCaption(description: String): String? =
        ExpertCaption.suggest(this, description)
    suspend fun generateDescription(description: String): String? =
        generate(designerPrompt(description))
}
