package com.alroy.pointify.designer

internal enum class DesignerAvailability { READY, DOWNLOADABLE, DOWNLOADING, UNAVAILABLE }

internal enum class BasicPromptStatus { RECOGNIZED, UNSUPPORTED, UNVERIFIED }

internal data class BasicPromptWord(val text: String, val status: BasicPromptStatus)

internal interface DesignerProvider : AutoCloseable {
    val guided: Boolean get() = false
    val allowsNoCandidate: Boolean get() = guided

    fun inspectWords(description: String): List<BasicPromptWord>? = null

    suspend fun availability(): DesignerAvailability
    suspend fun download(onProgress: (Long) -> Unit)
    suspend fun generate(prompt: String): String?
    suspend fun expertCaption(description: String): String? =
        ExpertCaption.suggest(this, description)
    suspend fun generateDescription(description: String): String? =
        generate(designerPrompt(description))
}
