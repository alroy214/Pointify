package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.alroy.pointify.core.DesignerCandidateParser
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.RetainedExpertRecipe
import com.alroy.pointify.core.saveGeneratedBytes
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Optional local backend. It owns cancellation and must never make network requests. */
internal fun interface ExpertRasterBackend {
    val validatesVocabulary: Boolean get() = false
    fun inspectPrompt(description: String): ExpertPromptReport? = null

    suspend fun generate(description: String): ByteArray?

    suspend fun generateWithRecipe(description: String): ExpertRecipeRender? = null
}

internal fun SpriteRecipeV2.retain(imageId: String, raster: ByteArray): RetainedExpertRecipe {
    val hash = MessageDigest.getInstance("SHA-256").digest(raster)
        .joinToString("") { "%02x".format(it) }
    return RetainedExpertRecipe(imageId, hash, seed, tokens().toList())
}

/** Provenance comes from the rendering backend, never by parsing a file or a profile. */
internal class ExpertRecipeRender(
    val recipe: SpriteRecipeV2,
    val png: ByteArray,
    val flameMotion: ExpertFlameMotion? = null
)

/** Validated, ephemeral raster. Opening a preview does not persist it or apply a pointer. */
internal class ExpertRasterDraft private constructor(
    private val png: ByteArray,
    val recipe: SpriteRecipeV2?,
    val flameMotion: ExpertFlameMotion?,
    val localNameHint: String? = null
) {
    fun withLocalNameHint(hint: String?): ExpertRasterDraft =
        ExpertRasterDraft(png, recipe, flameMotion, hint)

    fun previewBytes(): ByteArray = png.copyOf()

    fun use(
        images: LocalImages,
        existing: PointerDesign,
        hotspotX: Float,
        hotspotY: Float
    ): PointerDesign {
        require(hotspotX in 0f..1f && hotspotY in 0f..1f)
        val imageId = images.saveGeneratedBytes(png)
        var accepted = false
        return try {
            existing.copy(
                imageId = imageId,
                hotspotX = hotspotX,
                hotspotY = hotspotY,
                expertRecipe = recipe?.retain(imageId, images.exportBytes(imageId))
            ).also { accepted = true }
        } finally {
            if (!accepted) images.remove(imageId)
        }
    }

    companion object {
        private const val MAX_PNG_BYTES = 2 * 1024 * 1024
        private const val MAX_EDGE = 512
        private const val ALPHA_SHIFT = 24
        private const val MIN_ALPHA_COVERAGE = 128
        private const val MIN_VISIBLE_ALPHA = 128
        private val pngSignature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

        fun from(result: ByteArray): ExpertRasterDraft? =
            validate(result, recipe = null, flameMotion = null)

        fun fromRender(render: ExpertRecipeRender): ExpertRasterDraft? =
            validate(render.png, render.recipe, render.flameMotion)

        private fun validate(
            result: ByteArray,
            recipe: SpriteRecipeV2?,
            flameMotion: ExpertFlameMotion?
        ): ExpertRasterDraft? {
            if (result.size !in pngSignature.size..MAX_PNG_BYTES) return null
            val bytes = result.copyOf()
            return bytes.takeIf(::validatePng)?.let { ExpertRasterDraft(it, recipe, flameMotion) }
        }

        private fun validatePng(bytes: ByteArray): Boolean {
            if (pngSignature.indices.any { bytes[it] != pngSignature[it] }) return false
            val bitmap = decodeStaticPng(bytes)
            return bitmap?.let {
                try {
                    val pixels = IntArray(it.width * it.height)
                    it.getPixels(pixels, 0, it.width, 0, 0, it.width, it.height)
                    val visible = pixels.count { color ->
                        color ushr ALPHA_SHIFT >=
                            MIN_VISIBLE_ALPHA
                    }
                    val clear = pixels.count { color -> color ushr ALPHA_SHIFT == 0 }
                    val minimum = (pixels.size / MIN_ALPHA_COVERAGE).coerceAtLeast(1)
                    clear >= minimum && visible >= minimum && hasTransparentCorner(pixels, it.width)
                } finally {
                    it.recycle()
                }
            } ?: false
        }

        private fun decodeStaticPng(bytes: ByteArray): Bitmap? = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) {
                    decoder,
                    info,
                    _
                ->
                require(info.mimeType == "image/png" && !info.isAnimated)
                require(info.size.width in 1..MAX_EDGE && info.size.height in 1..MAX_EDGE)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
            }
        } catch (_: ImageDecoder.DecodeException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun hasTransparentCorner(pixels: IntArray, width: Int): Boolean =
            listOf(0, width - 1, pixels.size - width, pixels.lastIndex).any {
                pixels[it] ushr ALPHA_SHIFT ==
                    0
            }
    }
}

/** Keeps a failed Expert request independent from Basic mode and the existing editor. */
internal class ExpertRasterSession(
    private val generationTimeoutMs: Long,
    private val backend: ExpertRasterBackend?
) {
    constructor(backend: ExpertRasterBackend?) : this(GENERATION_TIMEOUT_MS, backend)

    private val lock = Mutex()
    val available: Boolean get() = backend != null
    val validatesVocabulary: Boolean get() = backend?.validatesVocabulary == true

    suspend fun inspectPrompt(description: String): ExpertPromptReport? =
        withContext(Dispatchers.IO) { backend?.inspectPrompt(description) }

    suspend fun generate(description: String): ExpertRasterDraft? =
        runGeneration(description, capture = false)

    suspend fun generateForPublication(description: String): ExpertRasterDraft? =
        runGeneration(description, capture = true)

    private suspend fun runGeneration(description: String, capture: Boolean): ExpertRasterDraft? {
        require(
            description.isNotBlank() && description.length <= DesignerCandidateParser.MAX_PROMPT
        )
        val provider = backend
        if (provider == null || !lock.tryLock()) return null
        try {
            return withTimeoutOrNull(generationTimeoutMs) {
                withContext(Dispatchers.IO) {
                    val input = provider.modelInput(description)
                    val rendered = provider.generateWithRecipe(input)
                    val draft = if (rendered != null) {
                        ExpertRasterDraft.fromRender(rendered)
                    } else if (!capture) {
                        provider.generate(input)?.let(ExpertRasterDraft::from)
                    } else {
                        null
                    }
                    currentCoroutineContext().ensureActive()
                    draft?.withLocalNameHint(expertPromptNameHint(description))
                }
            }
        } finally {
            lock.unlock()
        }
    }

    private fun ExpertRasterBackend.modelInput(description: String): String =
        if (validatesVocabulary) {
            inspectPrompt(description)?.modelPrompt
                ?: throw UnsupportedExpertPrompt()
        } else {
            description
        }

    private companion object {
        const val GENERATION_TIMEOUT_MS = 180_000L
    }
}
