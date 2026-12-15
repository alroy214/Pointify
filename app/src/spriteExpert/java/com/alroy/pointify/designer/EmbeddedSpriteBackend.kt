package com.alroy.pointify.designer

import android.content.res.AssetManager
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.security.MessageDigest
import java.util.Random
import org.json.JSONObject

/** Only the signed APK's exact, local model assets are used. No downloader or writable model copy. */
internal class EmbeddedSpriteBackend(
    private val assets: AssetManager,
    private val downloaded: (() -> ByteArray)? = null
) : ExpertRasterBackend {
    private val vocabulary by lazy {
        JSONObject(readPinned(VOCABULARY).decodeToString()).let { json ->
            json.keys().asSequence().associateWith { json.getInt(it) }
        }
    }
    private val promptLexicon by lazy {
        ExpertPromptLexicon(vocabulary, ExpertLanguagePacks.read(assets))
    }
    override val validatesVocabulary: Boolean get() = true

    override fun inspectPrompt(description: String): ExpertPromptReport =
        promptLexicon.inspect(description)

    private val palette by lazy { readPinned(PALETTE) }
    private val model by lazy {
        downloaded?.invoke()?.also { verify(it, MODEL) }
            ?: readPinned(MODEL)
    }

    override suspend fun generate(description: String): ByteArray {
        val prompt = EmbeddedSpriteSampler.caption(description, vocabulary)
        val result = EmbeddedSpriteSampler.sample(model, palette, prompt)
        return toPng(result)
    }

    /** Preview-only candidate path; the existing renderer is unchanged until parity is proven. */
    override suspend fun generateWithRecipe(description: String): ExpertRecipeRender {
        val seed = Random().nextInt().toLong() and 0xffff_ffffL
        val recipe = SpriteRecipeV2.capture(
            seed,
            EmbeddedSpriteSampler.caption(description, vocabulary)
        )
        val result = EmbeddedSpriteSampler.sampleWithNoise(
            model,
            palette,
            recipe.modelPrompt(),
            recipe.noise()
        )
        val token = vocabulary[description]?.toLong()
        val subject = description.takeIf {
            (it == "fire" || it == "flame") &&
                token != null && recipe.tokens().filter { id -> id != 0L } == listOf(token)
        }
        return ExpertRecipeRender(recipe, toPng(result), subject?.let(::spriteFlameMotion))
    }

    private fun readPinned(asset: Asset): ByteArray {
        val bytes = ByteArray(asset.size)
        DataInputStream(assets.open("pointify-expert-sprites/${asset.name}")).use { input ->
            input.readFully(bytes)
            check(input.read() < 0)
        }
        verify(bytes, asset)
        return bytes
    }

    private fun verify(bytes: ByteArray, asset: Asset) {
        check(bytes.size == asset.size)
        check(MessageDigest.getInstance("SHA-256").digest(bytes).toHexString() == asset.sha)
    }

    private fun toPng(pixels: IntArray): ByteArray {
        val side = EmbeddedSpriteSampler.PADDED_SIDE
        val bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, PNG_SETTING, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private data class Asset(val name: String, val size: Int, val sha: String)

    companion object {
        private const val PNG_SETTING = 100

        fun supports(abis: Array<String>): Boolean = abis.firstOrNull() == "arm64-v8a"

        private val MODEL = Asset(
            "model.onnx",
            17_670_779,
            "9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747"
        )
        private val PALETTE = Asset(
            "palette.bin",
            12_291,
            "c847f2c7a43df1354a77813c5dc68a2cefbcac211b0ac4159d7d91480a990650"
        )
        private val VOCABULARY = Asset(
            "vocab.json",
            192_974,
            "a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178"
        )
    }
}
