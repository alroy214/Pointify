package com.alroy.pointify.core

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.studioData by preferencesDataStore("studio")
enum class ThemeMode { System, Light, Dark }
data class SavedPointer(val id: String, val name: String, val design: PointerDesign)
data class StudioState(val draft: PointerDesign = PointerDesign(), val saved: List<SavedPointer> = emptyList(),
    val favorites: Set<String> = emptySet(), val theme: ThemeMode = ThemeMode.System, val dynamic: Boolean = true,
    val applied: PointerDesign? = null, val densityDisplay: Int? = null)

class StudioStore(context: Context) {
    private val data = context.applicationContext.studioData
    private val key = stringPreferencesKey("studio_state_v1")
    val states = data.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.map { decode(it[key]) }
    suspend fun change(transform: (StudioState) -> StudioState) { data.edit { p -> p[key] = encode(transform(decode(p[key]))) } }
    private fun design(d: PointerDesign) = JSONObject().put("shape",d.shape.name).put("fill",d.fill).put("outline",d.outline)
        .put("size",d.sizeDp.toDouble()).put("stroke",d.strokeDp.toDouble()).put("opacity",d.opacity.toDouble())
        .put("x",d.hotspotX.toDouble()).put("y",d.hotspotY.toDouble()).put("image",d.imageId ?: JSONObject.NULL)
    private fun parse(o: JSONObject): PointerDesign { val d=PointerDesign(); return PointerDesign(
        runCatching { Shape.valueOf(o.optString("shape")) }.getOrDefault(Shape.Arrow),o.optInt("fill",d.fill),o.optInt("outline",d.outline),
        o.optDouble("size",d.sizeDp.toDouble()).toFloat(),o.optDouble("stroke",d.strokeDp.toDouble()).toFloat(),o.optDouble("opacity",1.0).toFloat(),
        o.optDouble("x",d.hotspotX.toDouble()).toFloat(),o.optDouble("y",d.hotspotY.toDouble()).toFloat(),
        if(o.isNull("image")) null else o.optString("image").takeIf { it.matches(Regex("[a-f0-9-]{36}")) }).validated() }
    private fun encode(s: StudioState): String = JSONObject().put("draft",design(s.draft)).put("saved",JSONArray().apply { s.saved.forEach { put(JSONObject().put("id",it.id).put("name",it.name).put("design",design(it.design))) } }).put("favorites",JSONArray(s.favorites.toList())).put("theme",s.theme.name).put("dynamic",s.dynamic).put("applied",s.applied?.let(::design) ?: JSONObject.NULL).put("display",s.densityDisplay ?: JSONObject.NULL).toString()
    private fun decode(raw: String?): StudioState = runCatching {
        val o=JSONObject(raw ?: return StudioState()); val saved=o.optJSONArray("saved") ?: JSONArray(); val fav=o.optJSONArray("favorites") ?: JSONArray()
        StudioState(parse(o.optJSONObject("draft") ?: JSONObject()),(0 until saved.length()).map { val item=saved.getJSONObject(it); SavedPointer(item.getString("id"),item.getString("name"),parse(item.getJSONObject("design"))) },(0 until fav.length()).map { fav.getString(it) }.toSet(),runCatching { ThemeMode.valueOf(o.optString("theme")) }.getOrDefault(ThemeMode.System),o.optBoolean("dynamic",true),o.optJSONObject("applied")?.let(::parse),if(o.isNull("display")) null else o.optInt("display"))
    }.getOrDefault(StudioState())
}

object Presets {
    private fun item(id:String,name:String,shape:Shape,fill:Long,outline:Long,stroke:Float=1.5f) = SavedPointer(id,name,PointerDesign(fill=fill.toInt(),outline=outline.toInt(),strokeDp=stroke).withShape(shape))
    val all = listOf(
        item("glacier","Glacier",Shape.Arrow,0xff94caff,0xff143c65),
        item("paper","Paper",Shape.Arrow,0xfffafafa,0xff252932),
        item("ink","Ink",Shape.Arrow,0xff171c28,0xffeeeeee),
        item("orchid","Orchid",Shape.Arrow,0xffc3a5ff,0xff432870),
        item("mint","Mint",Shape.Dot,0xff86e1c2,0xff145c4a),
        item("solar","Solar",Shape.Ring,0xffffcc80,0xff684116),
        item("quartz","Quartz",Shape.Diamond,0xffefb5d9,0xff683255),
        item("target","Target",Shape.Cross,0xfff2f3fa,0xff333c56),
        item("prism","Prism",Shape.Triangle,0xffa6b5ff,0xff313d83),
        item("cobalt","Cobalt",Shape.Arrow,0xff4169e1,0xff14274c))
}
