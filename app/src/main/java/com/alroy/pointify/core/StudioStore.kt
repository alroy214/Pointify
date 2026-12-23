package com.alroy.pointify.core

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private fun parseLocalMicroPointerImage(o: JSONObject): LocalMicroPointerImage? =
    o.optJSONObject("localMicroPointerImage")?.let { image ->
        LocalMicroPointerImage(
            image.optString("id"),
            image.optDouble("x").toFloat(),
            image.optDouble("y").toFloat(),
            image.optDouble("opacity", 1.0).toFloat()
        )
    }

private fun retainedRecipeInteger(value: Any): Long = when (value) {
    is Int -> value.toLong()
    is Long -> value
    else -> error("Invalid Expert recipe integer")
}

private fun parseRetainedExpertRecipe(o: JSONObject): RetainedExpertRecipe? =
    o.optJSONObject("expertRecipe")?.let { recipe ->
        runCatching {
            val tokens = recipe.getJSONArray("tokens")
            require(tokens.length() == RETAINED_EXPERT_TOKEN_COUNT)
            RetainedExpertRecipe(
                recipe.get("imageId") as String,
                recipe.get("sha256") as String,
                retainedRecipeInteger(recipe.get("seed")),
                List(tokens.length()) { retainedRecipeInteger(tokens.get(it)) },
                if (recipe.has("originalSha256")) {
                    recipe.get("originalSha256") as String
                } else {
                    recipe.get("sha256") as String
                }
            )
        }.getOrNull()
    }

private fun RetainedExpertRecipe.encode() = JSONObject()
    .put("imageId", imageId).put("sha256", rasterSha256).put("seed", seed)
    .put("tokens", JSONArray(tokens)).put("originalSha256", originalRasterSha256)

private val ACCOUNT_COPY_KEY = Regex("[0-9a-f]{64}")
private val Context.studioData by preferencesDataStore("studio")
enum class ThemeMode { System, Light, Dark }
data class SavedPointer(
    val id: String,
    val name: String,
    val design: PointerDesign,
    val createdLocally: Boolean = false
) {
    internal val canPublishFromStudio: Boolean
        get() = createdLocally && design.imageId == null
}
data class StudioState(
    val draft: PointerDesign = PointerDesign(
        fill = 0xfffafafa.toInt(),
        outline = 0xff171717.toInt(),
        strokeDp = 1.1f
    ).withShape(Shape.ClassicArrow),
    val saved: List<SavedPointer> = emptyList(),
    val favorites: Set<String> = emptySet(),
    val theme: ThemeMode = ThemeMode.System,
    val dynamic: Boolean = false,
    val densityDisplay: Int? = null,
    val appearance: Appearance = Appearance(),
    val remouseOnBoot: Boolean = false,
    val lastPointerRequest: PointerRequest? = null,
    val customColors: List<Int> = emptyList(),
    val savedDraft: PointerDesign? = null,
    val activeProfileId: String? = null,
    val adaptiveScalingEnabled: Boolean = true,
    val displayScaleOverrides: Map<String, Float> = emptyMap(),
    val disabledPointerRequest: PointerRequest? = null,
    val accountDesignCopies: Map<String, String> = emptyMap()
)

internal fun StudioState.saveProfile(
    id: String,
    name: String?,
    snapshot: PointerDesign,
    localAuthoring: Boolean = false
): StudioState {
    val existing = saved.firstOrNull { it.id == id }
    val profile = if (existing != null) {
        existing.copy(
            design = snapshot.validated(),
            createdLocally = existing.createdLocally && localAuthoring && snapshot.imageId == null
        )
    } else {
        SavedPointer(
            id,
            validateProfileName(requireNotNull(name)),
            snapshot.validated(),
            createdLocally = localAuthoring && snapshot.imageId == null
        )
    }
    // Saving a library entry is not applying it to the Home pointer.
    return copy(
        saved = if (existing ==
            null
        ) {
            saved + profile
        } else {
            saved.map { if (it.id == id) profile else it }
        }
    )
}

data class PointerRequest(val design: PointerDesign, val density: Float)

data class Appearance(
    val accent: Int? = null,
    val surface: Int? = null,
    val foreground: Int? = null,
    val textScale: Float = 1f,
    val uiScale: Float = 1f,
    val roundedPanels: Boolean = true,
    val compact: Boolean = false,
    val bottomNavigation: Boolean = false
) {
    fun encode() = JSONObject().put("accent", accent ?: JSONObject.NULL)
        .put("surface", surface ?: JSONObject.NULL).put("foreground", foreground ?: JSONObject.NULL)
        .put("textScale", textScale.toDouble()).put("uiScale", uiScale.toDouble())
        .put(
            "roundedPanels",
            roundedPanels
        ).put("compact", compact).put("bottomNavigation", bottomNavigation)

    companion object {
        fun decode(json: JSONObject?): Appearance {
            val o = json ?: return Appearance()
            fun color(key: String) = if (o.isNull(key)) {
                null
            } else {
                o.optInt(key) or
                    0xff000000.toInt()
            }
            return Appearance(
                accent = color("accent"),
                surface = color("surface"),
                foreground = color("foreground"),
                textScale =
                o.optDouble("textScale", 1.0).toFloat().takeIf {
                    it.isFinite()
                }?.coerceIn(PointerLimits.TEXT_SCALE)
                    ?: 1f,
                uiScale =
                o.optDouble("uiScale", 1.0).toFloat().takeIf {
                    it.isFinite()
                }?.coerceIn(PointerLimits.UI_SCALE)
                    ?: 1f,
                roundedPanels = o.optBoolean("roundedPanels", true),
                compact = o.optBoolean("compact"),
                bottomNavigation = o.optBoolean("bottomNavigation")
            )
        }
    }
}

class StudioStore(context: Context) {
    private val data = context.applicationContext.studioData
    private val key = stringPreferencesKey("studio_state_v1")
    val states = data.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map { decode(it[key]) }
    suspend fun change(transform: (StudioState) -> StudioState) {
        data.edit { p ->
            p[key] =
                encode(transform(decode(p[key])))
        }
    }

    internal suspend fun changeAndRead(transform: (StudioState) -> StudioState): StudioState {
        val committed = data.edit { p -> p[key] = encode(transform(decode(p[key]))) }
        return decode(committed[key])
    }

    internal fun encodeDraftSnapshot(draft: PointerDesign): String =
        design(draft.validated()).toString()

    internal fun decodeDraftSnapshot(snapshot: String): PointerDesign = parse(JSONObject(snapshot))

    private fun design(d: PointerDesign) =
        JSONObject().put("shape", d.shape.name).put("fill", d.fill).put("outline", d.outline)
            .put(
                "size",
                d.sizeDp.toDouble()
            ).put("stroke", d.strokeDp.toDouble()).put("opacity", d.opacity.toDouble())
            .put("x", d.hotspotX.toDouble()).put("y", d.hotspotY.toDouble()).put(
                "image",
                d.imageId ?: JSONObject.NULL
            ).put("defaultScale", d.defaultScale.toDouble())
            .put("externalScaleOverride", d.externalScaleOverride?.toDouble() ?: JSONObject.NULL)
            .apply {
                d.expertRecipe?.let { put("expertRecipe", it.encode()) }
                if (d.microPointer) put("microPointer", true)
                if (d.microPointerStyle != MicroPointerStyle.Arrow) {
                    put("microPointerStyle", d.microPointerStyle.name)
                }
                d.microPointerSavedShape?.let { put("microPointerSavedShape", it.name) }
                d.localMicroPointerImage?.let { image ->
                    put(
                        "localMicroPointerImage",
                        JSONObject().put("id", image.id)
                            .put("x", image.hotspotX.toDouble())
                            .put("y", image.hotspotY.toDouble())
                            .put("opacity", image.opacity.toDouble())
                    )
                }
                if (d.microPointerSize != DEFAULT_MICRO_POINTER_SIZE) {
                    put("microPointerSize", d.microPointerSize.toDouble())
                }
                d.microPointerX?.takeIf {
                    it.isFinite()
                }?.let { put("microPointerX", it.toDouble()) }
                d.microPointerY?.takeIf {
                    it.isFinite()
                }?.let { put("microPointerY", it.toDouble()) }
            }

    private fun parse(
        o: JSONObject,
        legacyDefault: Float = PointerLimits.DEFAULT_DISPLAY_SCALE,
        legacyExternal: Float? = null
    ): PointerDesign {
        val d = PointerDesign()
        return PointerDesign(
            runCatching {
                Shape.valueOf(o.optString("shape"))
            }.getOrDefault(Shape.Arrow),
            o.optInt("fill", d.fill), o.optInt("outline", d.outline),
            o.optDouble(
                "size",
                d.sizeDp.toDouble()
            ).toFloat(),
            o.optDouble(
                "stroke",
                d.strokeDp.toDouble()
            ).toFloat(),
            o.optDouble("opacity", 1.0).toFloat(),
            o.optDouble(
                "x",
                d.hotspotX.toDouble()
            ).toFloat(),
            o.optDouble("y", d.hotspotY.toDouble()).toFloat(),
            if (o.isNull("image")) {
                null
            } else {
                o.optString("image").takeIf {
                    it.matches(Regex("[a-f0-9-]{36}"))
                }
            },
            defaultScale = o.optDouble("defaultScale", legacyDefault.toDouble()).toFloat(),
            externalScaleOverride = if (o.has("externalScaleOverride")) {
                if (o.isNull("externalScaleOverride")) {
                    null
                } else {
                    o.optDouble("externalScaleOverride").toFloat()
                }
            } else {
                legacyExternal
            },
            microPointer = o.optBoolean("microPointer", false),
            microPointerX = o.optDouble("microPointerX").toFloat().takeIf { it.isFinite() },
            microPointerY = o.optDouble("microPointerY").toFloat().takeIf { it.isFinite() },
            microPointerStyle = MicroPointerStyle.entries.firstOrNull {
                it.name == o.optString("microPointerStyle")
            } ?: MicroPointerStyle.Arrow,
            microPointerSavedShape = Shape.entries.firstOrNull {
                it.name == o.optString("microPointerSavedShape")
            },
            microPointerSize = o.optDouble(
                "microPointerSize",
                DEFAULT_MICRO_POINTER_SIZE.toDouble()
            ).toFloat(),
            localMicroPointerImage = parseLocalMicroPointerImage(o),
            expertRecipe = parseRetainedExpertRecipe(o)
        ).validated()
    }

    private fun encode(s: StudioState): String = JSONObject().put("draft", design(s.draft)).put(
        "saved",
        JSONArray().apply {
            s.saved.forEach {
                put(
                    JSONObject().put(
                        "id",
                        it.id
                    ).put("name", it.name).put("design", design(it.design))
                        .put("createdLocally", it.createdLocally)
                )
            }
        }
    ).put(
        "favorites",
        JSONArray(s.favorites.toList())
    ).put("theme", s.theme.name).put("dynamic", s.dynamic)
        .put(
            "display",
            s.densityDisplay ?: JSONObject.NULL
        )
        .put("appearance", s.appearance.encode()).put("remouseOnBoot", s.remouseOnBoot)
        .put("adaptiveScalingEnabled", s.adaptiveScalingEnabled)
        .put("displayScaleOverrides", JSONObject(s.displayScaleOverrides))
        .put("customColors", JSONArray(s.customColors))
        .put("activeProfileId", s.activeProfileId ?: JSONObject.NULL)
        .put("savedDraft", s.savedDraft?.let { design(it) } ?: JSONObject.NULL)
        .put("accountDesignCopies", encodeAccountCopies(s))
        .put(
            "lastPointerRequest",
            s.lastPointerRequest?.let {
                JSONObject().put("design", design(it.design)).put("density", it.density.toDouble())
            } ?: JSONObject.NULL
        ).put(
            "disabledPointerRequest",
            s.disabledPointerRequest?.let {
                JSONObject().put("design", design(it.design)).put("density", it.density.toDouble())
            } ?: JSONObject.NULL
        ).toString()
    private fun displayScale(json: JSONObject, key: String): Float =
        json.optDouble(key, PointerLimits.DEFAULT_DISPLAY_SCALE.toDouble()).toFloat()
            .takeIf { it.isFinite() }?.coerceIn(PointerLimits.DISPLAY_SCALE)
            ?: PointerLimits.DEFAULT_DISPLAY_SCALE

    private fun decode(raw: String?): StudioState = runCatching {
        val o = JSONObject(raw ?: return StudioState())
        val saved =
            o.optJSONArray("saved") ?: JSONArray()
        val fav =
            o.optJSONArray("favorites") ?: JSONArray()
        val legacyDefault = displayScale(o, "tabletScale")
        val legacyExternal = displayScale(o, "externalScale").takeUnless { it == legacyDefault }
        StudioState(
            parse(o.optJSONObject("draft") ?: JSONObject(), legacyDefault, legacyExternal),
            (0 until saved.length()).map {
                val item = saved.getJSONObject(it)
                SavedPointer(
                    item.getString("id"),
                    item.getString("name"),
                    parse(item.getJSONObject("design"), legacyDefault, legacyExternal),
                    item.opt("createdLocally") == true
                )
            },
            (
                0 until
                    fav.length()
                ).map {
                fav.getString(it)
            }.toSet(),
            runCatching {
                ThemeMode.valueOf(o.optString("theme"))
            }.getOrDefault(ThemeMode.System),
            o.optBoolean("dynamic", false),
            densityDisplay = if (o.isNull("display")) null else o.optInt("display"),
            appearance = Appearance.decode(o.optJSONObject("appearance")),
            customColors = o.optJSONArray("customColors")?.let { colors ->
                (0 until minOf(colors.length(), PointerLimits.MAX_PERSONAL_COLORS)).map {
                    colors.getInt(it) or
                        0xff000000.toInt()
                }.distinct()
            } ?: emptyList(),
            remouseOnBoot = o.optBoolean("remouseOnBoot"),
            savedDraft = o.optJSONObject("savedDraft")?.let {
                parse(it, legacyDefault, legacyExternal)
            },
            activeProfileId = if (o.isNull("activeProfileId")) {
                null
            } else {
                o.optString("activeProfileId").takeIf { id ->
                    (
                        0 until
                            saved.length()
                        ).any { saved.getJSONObject(it).getString("id") == id }
                }
            },
            lastPointerRequest = decodeRequest(o.optJSONObject("lastPointerRequest")),
            adaptiveScalingEnabled = o.optBoolean("adaptiveScalingEnabled", true),
            displayScaleOverrides = decodeDisplayScales(o.optJSONObject("displayScaleOverrides")),
            disabledPointerRequest = decodeRequest(o.optJSONObject("disabledPointerRequest")),
            accountDesignCopies = decodeAccountCopies(o.optJSONObject("accountDesignCopies"), saved)
        )
    }.getOrDefault(StudioState())

    private fun decodeDisplayScales(json: JSONObject?): Map<String, Float> {
        if (json == null) return emptyMap()
        return json.keys().asSequence().mapNotNull { key ->
            val scale = json.optDouble(key).toFloat()
            if (key.matches(Regex("v1:[a-f0-9]{64}")) && scale in PointerLimits.DISPLAY_SCALE) {
                key to scale
            } else {
                null
            }
        }.toMap()
    }

    private fun decodeRequest(request: JSONObject?): PointerRequest? {
        if (request == null) return null
        val density = request.optDouble("density").toFloat()
        val pointer = request.optJSONObject("design")
        return if (pointer != null && density.isFinite() && density > 0f) {
            PointerRequest(parse(pointer), density)
        } else {
            null
        }
    }
}

private fun encodeAccountCopies(state: StudioState): JSONObject {
    val ids = state.saved.mapTo(mutableSetOf()) { it.id }
    val active = state.accountDesignCopies.filterValues { it.substringBefore('|') in ids }
    return JSONObject(active)
}

private fun decodeAccountCopies(copies: JSONObject?, saved: JSONArray): Map<String, String> {
    val ids = (0 until saved.length()).mapTo(mutableSetOf()) {
        saved.getJSONObject(it).getString("id")
    }
    val value = copies ?: return emptyMap()
    return value.keys().asSequence().filter { key ->
        key.matches(ACCOUNT_COPY_KEY) && value.optString(key).substringBefore('|') in ids
    }.associateWith(value::getString)
}

enum class PresetStyle { Windows, Dex, Ios, Studio }

object Presets {
    data class Collection(val style: PresetStyle, val pointers: List<SavedPointer>)

    private fun item(
        id: String,
        name: String,
        shape: Shape,
        fill: Long,
        outline: Long,
        stroke: Float = 1.5f,
        opacity: Float = 1f
    ) = SavedPointer(
        id,
        name,
        PointerDesign(
            fill = fill.toInt(),
            outline = outline.toInt(),
            strokeDp = stroke,
            opacity = opacity
        ).withShape(shape)
    )

    private val studio = listOf(
        item("glacier", "Glacier", Shape.Arrow, 0xff94caff, 0xff143c65),
        item("paper", "Paper", Shape.Arrow, 0xfffafafa, 0xff252932),
        item("ink", "Ink", Shape.Arrow, 0xff171c28, 0xffeeeeee),
        item("orchid", "Orchid", Shape.Arrow, 0xffc3a5ff, 0xff432870),
        item("mint", "Mint", Shape.Dot, 0xff86e1c2, 0xff145c4a),
        item("solar", "Solar", Shape.Ring, 0xffffcc80, 0xff684116),
        item("quartz", "Quartz", Shape.Diamond, 0xffefb5d9, 0xff683255),
        item("target", "Target", Shape.Cross, 0xfff2f3fa, 0xff333c56),
        item("prism", "Prism", Shape.Triangle, 0xffa6b5ff, 0xff313d83),
        item("cobalt", "Cobalt", Shape.Arrow, 0xff4169e1, 0xff14274c)
    )

    val collections = listOf(
        Collection(
            PresetStyle.Windows,
            listOf(
                item(
                    "classic-white",
                    "Classic white",
                    Shape.ClassicArrow,
                    0xfffafafa,
                    0xff171717,
                    1.1f
                ),
                item(
                    "classic-black",
                    "Classic black",
                    Shape.ClassicArrow,
                    0xff111111,
                    0xffeeeeee,
                    1.1f
                ),
                item("classic-hand", "Link hand", Shape.LinkHand, 0xfffafafa, 0xff171717, 1.1f),
                item("classic-text", "Text beam", Shape.TextBeam, 0xff111111, 0xffeeeeee, .75f)
            )
        ),
        Collection(
            PresetStyle.Dex,
            listOf(
                item(
                    "dex-modern-white",
                    "Modern DeX light",
                    Shape.ModernDex,
                    0xfffafafa,
                    0xff171717,
                    2f
                ),
                item(
                    "dex-modern-black",
                    "Modern DeX dark",
                    Shape.ModernDex,
                    0xff171717,
                    0xfffafafa,
                    2f
                ),
                item(
                    "dex-modern-blue",
                    "Modern DeX blue",
                    Shape.ModernDex,
                    0xff99c7ff,
                    0xff142d59,
                    2f
                ),
                item(
                    "slim-white",
                    "Classic DeX light",
                    Shape.SlimArrow,
                    0xffeeeeee,
                    0xff292c32,
                    1f
                ),
                item("slim-dark", "Classic DeX dark", Shape.SlimArrow, 0xff171c25, 0xffeeeeee, 1f),
                item("slim-blue", "Classic DeX blue", Shape.SlimArrow, 0xff99c7ff, 0xff142d59, 1f)
            )
        ),
        Collection(
            PresetStyle.Ios,
            listOf(
                item("soft-circle", "Soft circle", Shape.Dot, 0xff7d858e, 0xffe0e5eb, 1.25f, .72f),
                item("bright-ring", "Bright ring", Shape.Ring, 0xffeeeeee, 0xff373d46, 1.1f, .88f),
                item("dark-circle", "Dark circle", Shape.Dot, 0xff252831, 0xffcdd2da, 1.2f, .82f)
            )
        ),
        Collection(PresetStyle.Studio, studio)
    )
    val all = collections.flatMap { it.pointers }
    val featured = collections.take(3).map { it.pointers.first() }
}
