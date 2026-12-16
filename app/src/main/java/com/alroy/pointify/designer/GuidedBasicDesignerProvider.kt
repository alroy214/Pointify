package com.alroy.pointify.designer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class GuidedBasicDesignerProvider : DesignerProvider {
    override val guided: Boolean get() = true
    override suspend fun availability() = DesignerAvailability.READY

    override suspend fun download(onProgress: (Long) -> Unit) = Unit

    override suspend fun generate(prompt: String): String? = withContext(Dispatchers.Default) {
        ensureActive()
        val candidate = GuidedBasicSpec.read(prompt)?.wire()
        ensureActive()
        candidate
    }

    override suspend fun generateDescription(description: String) = generate(description)

    override fun close() = Unit
}

/** Preserve Nano's installed and provisionable paths. Switch once on definite unavailability. */
internal class BasicDesignerSelector(nano: DesignerProvider?) : DesignerProvider {
    private var selected: DesignerProvider = nano ?: GuidedBasicDesignerProvider()

    override val guided: Boolean get() = selected.guided

    override suspend fun availability(): DesignerAvailability {
        val state = try {
            selected.availability()
        } catch (_: LinkageError) {
            DesignerAvailability.UNAVAILABLE
        }
        if (state != DesignerAvailability.UNAVAILABLE || guided) return state
        val previous = selected
        selected = GuidedBasicDesignerProvider()
        close(previous)
        return DesignerAvailability.READY
    }

    override suspend fun download(onProgress: (Long) -> Unit) = selected.download(onProgress)
    override suspend fun generate(prompt: String): String? = selected.generate(prompt)
    override suspend fun generateDescription(description: String): String? =
        selected.generateDescription(description)

    override fun close() = close(selected)

    private fun close(provider: DesignerProvider) {
        try {
            provider.close()
        } catch (_: Exception) {
        } catch (_: LinkageError) {
        }
    }
}
