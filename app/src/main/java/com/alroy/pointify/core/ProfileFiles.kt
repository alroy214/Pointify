package com.alroy.pointify.core

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/** A profile is portable design data only, never an application-state snapshot. */
internal object ProfileFiles {
    const val MAX_BYTES = 12 * 1024 * 1024
    private const val RECIPE_PROFILE_VERSION = 3
    private const val MAX_TOKEN_TEXT_LENGTH = 72
    private const val HASH_TEXT_LENGTH = 64
    private const val IMAGE_BASE64_LIMIT = ((MAX_POINTER_IMAGE_BYTES + 2) / 3) * 4
    private val versionOneFields = setOf(
        "format", "version", "name", "shape", "fill", "outline", "size",
        "stroke", "opacity", "x", "y", "image"
    )

    private val versionTwoFields = versionOneFields + setOf("defaultScale", "externalScaleOverride")
    private val versionThreeFields =
        versionTwoFields + setOf(
            "expertSeed",
            "expertTokens",
            "expertRasterSha256",
            "expertOriginalSha256"
        )

    fun filename(profile: SavedPointer): String =
        profile.name.replace(Regex("[^\\p{L}\\p{N} _.-]"), "_").trim(' ', '.')
            .take(PointerLimits.MAX_NAME_LENGTH).ifBlank { "Pointer" } + ".pointify"

    fun encode(
        profile: SavedPointer,
        images: LocalImages,
        includeExpertRecipe: Boolean = true
    ): ByteArray {
        val d = profile.design.validated()
        val customScaling = d.defaultScale != PointerLimits.DEFAULT_DISPLAY_SCALE ||
            d.externalScaleOverride != null
        val recipe = d.expertRecipe.takeIf { includeExpertRecipe }
        val image = d.imageId?.let(images::exportBytes)
        if (recipe != null) require(recipe.matchesRaster(requireNotNull(image)))
        val version = when {
            recipe != null -> RECIPE_PROFILE_VERSION
            customScaling -> 2
            else -> 1
        }
        return JSONObject().put("format", "pointify-profile")
            .put("version", version)
            .put("name", validateProfileName(profile.name))
            .put("shape", d.shape.name).put("fill", opaqueColor(d.fill))
            .put("outline", opaqueColor(d.outline))
            .put("size", d.sizeDp.toDouble()).put("stroke", d.strokeDp.toDouble())
            .put("opacity", d.opacity.toDouble()).put("x", d.hotspotX.toDouble())
            .put("y", d.hotspotY.toDouble())
            .put(
                "image",
                image?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: JSONObject.NULL
            )
            .apply {
                if (version >= 2) {
                    put("defaultScale", d.defaultScale.toDouble())
                    put(
                        "externalScaleOverride",
                        d.externalScaleOverride?.toDouble() ?: JSONObject.NULL
                    )
                }
                if (recipe != null) {
                    put("expertSeed", recipe.seed)
                    put("expertTokens", recipe.tokens.joinToString(","))
                    put("expertRasterSha256", recipe.rasterSha256)
                    put("expertOriginalSha256", recipe.originalRasterSha256)
                }
            }.toString().toByteArray(Charsets.UTF_8).also { require(it.size <= MAX_BYTES) }
    }

    fun read(context: Context, uri: Uri, images: LocalImages): SavedPointer {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(PointerLimits.IO_BUFFER_BYTES)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(n > 0 && out.size() + n <= MAX_BYTES) {
                    "Profile exceeds 12 MB or cannot be read"
                }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: error("File unavailable")
        return decode(bytes, images)
    }

    fun decode(bytes: ByteArray, images: LocalImages): SavedPointer {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) {
            "Invalid profile size (maximum 12 MB)"
        }
        val json = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()

        val values = readProfileFields(json)
        val (name, design) = decodeScalarDesign(values)
        // All scalar validation precedes filesystem side effects.
        val id = UUID.randomUUID().toString()
        val bytesOfImage = decodeEmbeddedImage(values["image"])
        val portableRecipe = if (values["version"] == "3") {
            val tokens = requireNotNull(values["expertTokens"]).split(',').map { it.toLong() }
            RetainedExpertRecipe(
                id,
                requireNotNull(values["expertRasterSha256"]),
                requireNotNull(values["expertSeed"]).toLong(),
                tokens,
                values["expertOriginalSha256"] ?: requireNotNull(values["expertRasterSha256"])
            ).also { require(it.matchesRaster(requireNotNull(bytesOfImage))) }
        } else {
            null
        }
        val image = bytesOfImage?.let(images::importUserBytes)
        var accepted = false
        return try {
            val recipe = portableRecipe?.let { original ->
                val restoredId = requireNotNull(image)
                images.rebindExpertRecipe(original, requireNotNull(bytesOfImage), restoredId)
            }
            SavedPointer(id, name, design.copy(imageId = image, expertRecipe = recipe))
                .also { accepted = true }
        } finally {
            if (!accepted) image?.let(images::remove)
        }
    }

    private fun readProfileFields(json: String): Map<String, String?> {
        // Read a flat, exact schema. JSONObject getters coerce strings and
        // truncate numbers; duplicate keys may overwrite earlier values.
        val values = mutableMapOf<String, String?>()
        JsonReader(StringReader(json)).use { reader ->
            reader.isLenient = false
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a profile object" }
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                require(key in versionThreeFields) { "Unsupported profile field" }
                require(!values.containsKey(key)) { "Duplicate profile field" }
                values[key] = readProfileField(reader, key)
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Unexpected data after profile" }
        }
        val expected = when (values["version"]) {
            "1" -> versionOneFields
            "2" -> versionTwoFields
            "3" -> if (values.containsKey("expertOriginalSha256")) {
                versionThreeFields
            } else {
                versionThreeFields - "expertOriginalSha256"
            }
            else -> error("Unsupported profile version")
        }
        require(values.keys == expected) { "Incomplete profile or unexpected fields" }
        return values
    }

    private fun readProfileField(reader: JsonReader, key: String): String? {
        val token = reader.peek()
        return when (key) {
            "format", "name", "shape", "expertTokens", "expertRasterSha256",
            "expertOriginalSha256" -> {
                require(token == JsonToken.STRING) { "Invalid $key type" }
                reader.nextString().also {
                    if (key == "expertTokens") require(it.length <= MAX_TOKEN_TEXT_LENGTH)
                    if (key == "expertRasterSha256" || key == "expertOriginalSha256") {
                        require(it.length == HASH_TEXT_LENGTH)
                    }
                }
            }
            "image" -> when (token) {
                JsonToken.NULL -> {
                    reader.nextNull()
                    null
                }
                JsonToken.STRING -> reader.nextString()
                else -> error("Invalid image type")
            }
            else -> {
                if (key == "externalScaleOverride" && token == JsonToken.NULL) {
                    reader.nextNull()
                    null
                } else {
                    require(token == JsonToken.NUMBER) { "Invalid $key type" }
                    reader.nextString().also {
                        require(it.length <= PointerLimits.MAX_NUMBER_TEXT_LENGTH) {
                            "Invalid $key number"
                        }
                    }
                }
            }
        }
    }

    private fun decodeScalarDesign(values: Map<String, String?>): Pair<String, PointerDesign> {
        fun string(key: String): String = requireNotNull(values[key])
        fun integer(key: String): Int =
            requireNotNull(string(key).toIntOrNull()) { "Invalid $key integer" }
        fun number(key: String, min: Double, max: Double): Float {
            val value = string(key).toDoubleOrNull()
            require(value != null && value.isFinite() && value in min..max) { "Invalid $key" }
            return value.toFloat()
        }
        require(
            string("format") == "pointify-profile" &&
                integer("version") in 1..RECIPE_PROFILE_VERSION
        ) {
            "Unsupported profile format"
        }
        val name = validateProfileName(string("name"))
        val shape = Shape.entries.firstOrNull { it.name == string("shape") }
            ?: error("Unsupported pointer shape")
        val design = PointerDesign(
            shape = shape,
            fill = opaqueColor(integer("fill")),
            outline = opaqueColor(integer("outline")),
            sizeDp = number(
                "size",
                PointerLimits.SIZE.start.toDouble(),
                PointerLimits.SIZE.endInclusive.toDouble()
            ),
            strokeDp = number(
                "stroke",
                PointerLimits.STROKE.start.toDouble(),
                PointerLimits.STROKE.endInclusive.toDouble()
            ),
            opacity = number(
                "opacity",
                PointerLimits.MIN_OPACITY_WIRE,
                PointerLimits.MAX_OPACITY.toDouble()
            ),
            // Float 0.99 exported as Double is slightly above decimal 0.99.
            hotspotX = number("x", 0.0, PointerLimits.HOTSPOT.endInclusive.toDouble()),
            hotspotY = number("y", 0.0, PointerLimits.HOTSPOT.endInclusive.toDouble()),
            defaultScale = if (integer("version") >= 2) {
                number(
                    "defaultScale",
                    PointerLimits.DISPLAY_SCALE.start.toDouble(),
                    PointerLimits.DISPLAY_SCALE.endInclusive.toDouble()
                )
            } else {
                PointerLimits.DEFAULT_DISPLAY_SCALE
            },
            externalScaleOverride = values["externalScaleOverride"]?.let {
                number(
                    "externalScaleOverride",
                    PointerLimits.DISPLAY_SCALE.start.toDouble(),
                    PointerLimits.DISPLAY_SCALE.endInclusive.toDouble()
                )
            }
        )
        return name to design
    }

    private fun decodeEmbeddedImage(encodedImage: String?): ByteArray? =
        encodedImage?.let { encoded ->
            require(encoded.isNotEmpty() && encoded.length <= IMAGE_BASE64_LIMIT) {
                "Invalid embedded image size"
            }
            val decoded = Base64.decode(encoded, Base64.DEFAULT)
            require(
                decoded.size <= MAX_POINTER_IMAGE_BYTES &&
                    Base64.encodeToString(decoded, Base64.NO_WRAP) == encoded
            ) {
                "Invalid embedded image encoding"
            }
            decoded
        }

    private fun RetainedExpertRecipe.matchesRaster(bytes: ByteArray): Boolean =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) } == rasterSha256

    private fun opaqueColor(color: Int): Int {
        require(color ushr PointerLimits.ALPHA_SHIFT == PointerLimits.OPAQUE_ALPHA) {
            "Pointer colors must be opaque; use transparency instead"
        }
        return color
    }
}
