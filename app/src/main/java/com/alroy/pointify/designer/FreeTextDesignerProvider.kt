package com.alroy.pointify.designer

import android.content.res.AssetManager
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Android's asset packager expands .gz entries; keep the pinned compressed bytes opaque.
internal const val FREE_TEXT_MODEL_FILE = "free-text-v1.p95pack"

/** Signed APK asset; all input processing is local and returns only an editable proposal. */
internal class FreeTextDesignerProvider(private val assets: AssetManager) : DesignerProvider {
    override val allowsNoCandidate: Boolean get() = true

    private val model: WordPieceCursorHead? by lazy {
        try {
            val bytes = ByteArray(MODEL_BYTES)
            DataInputStream(assets.open(MODEL_PATH)).use {
                it.readFully(bytes)
                check(it.read() == -1)
            }
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
            check(sha == MODEL_SHA256)
            WordPieceCursorHead(ByteArrayInputStream(bytes))
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    override suspend fun availability(): DesignerAvailability = withContext(Dispatchers.IO) {
        // A non-empty asset is not enough: validate length, digest and model structure
        // before advertising this input method to the editor.
        if (model != null) DesignerAvailability.READY else DesignerAvailability.UNAVAILABLE
    }

    override suspend fun download(onProgress: (Long) -> Unit) = Unit

    override suspend fun generate(prompt: String): String? = withContext(Dispatchers.Default) {
        ensureActive()
        val candidate = FreeTextCursor.candidate(prompt, ::embed)
        ensureActive()
        candidate?.wire()
    }

    override fun inspectWords(description: String): List<BasicPromptWord> =
        FreeTextCursor.inspectWords(description)

    override suspend fun generateDescription(description: String): String? = generate(description)

    override suspend fun expertCaption(description: String): String? =
        withContext(Dispatchers.Default) {
            ensureActive()
            val text = FreeTextCursor.expertCaption(description, ::embed)
            ensureActive()
            text
        }

    private fun embed(input: String): FloatArray? {
        val engine = model ?: return null
        val encoded = engine.tokenize(input)
        return encoded.takeIf { it.isNotEmpty() }?.let(engine::scores)
    }

    override fun close() = Unit

    private companion object {
        const val MODEL_PATH = "designer/$FREE_TEXT_MODEL_FILE"
        const val MODEL_BYTES = 1_558_746
        const val MODEL_SHA256 = "7f55206b963ff78160ed84204fa180f8671cb52198ec8b5bc4f0c59042552b0f"
    }
}
