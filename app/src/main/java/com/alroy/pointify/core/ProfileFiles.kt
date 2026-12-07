package com.alroy.pointify.core

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

internal object ProfileFiles {
    private const val LIMIT = 12 * 1024 * 1024
    fun filename(profile: SavedPointer): String =
        profile.name.replace(Regex("[^\\p{L}\\p{N} _.-]"), "_").trim(' ','.').take(40).ifBlank { "Pointer" } + ".pointify"

    fun encode(profile: SavedPointer, images: LocalImages): ByteArray {
        val d=profile.design.validated()
        return JSONObject().put("format","pointify-profile").put("version",1).put("name",profile.name)
            .put("shape",d.shape.name).put("fill",d.fill).put("outline",d.outline)
            .put("size",d.sizeDp.toDouble()).put("stroke",d.strokeDp.toDouble()).put("opacity",d.opacity.toDouble())
            .put("x",d.hotspotX.toDouble()).put("y",d.hotspotY.toDouble())
            .put("image",d.imageId?.let { Base64.encodeToString(images.exportBytes(it),Base64.NO_WRAP) } ?: JSONObject.NULL)
            .toString().toByteArray(Charsets.UTF_8).also { require(it.size<=LIMIT) }
    }

    fun read(context: Context, uri: Uri, images: LocalImages): SavedPointer {
        val bytes=context.contentResolver.openInputStream(uri)?.use { input ->
            val out=ByteArrayOutputStream(); val buffer=ByteArray(8192)
            while(true) {
                val n=input.read(buffer); if(n<0) break
                require(out.size()+n<=LIMIT) { "Profile exceeds 12 MB" }
                out.write(buffer,0,n)
            }
            out.toByteArray()
        } ?: error("File unavailable")
        return decode(bytes,images)
    }

    fun decode(bytes: ByteArray, images: LocalImages): SavedPointer {
        require(bytes.size<=LIMIT) { "Profile exceeds 12 MB" }
        val o=JSONObject(bytes.toString(Charsets.UTF_8))
        require(o.getString("format")=="pointify-profile" && o.getInt("version")==1) { "Unsupported profile format" }
        val name=o.getString("name").trim()
        require(name.isNotEmpty() && name.length<=40 && name.none { it.isISOControl() }) { "Invalid profile name" }
        fun number(key:String,min:Double,max:Double):Float {
            val v=o.getDouble(key); require(v.isFinite() && v in min..max) { "Invalid "+key }; return v.toFloat()
        }
        val design=PointerDesign(shape=Shape.valueOf(o.getString("shape")),fill=o.getInt("fill"),outline=o.getInt("outline"),
            sizeDp=number("size",16.0,64.0),strokeDp=number("stroke",0.0,4.0),opacity=number("opacity",0.1,1.0),
            hotspotX=number("x",0.0,0.990001),hotspotY=number("y",0.0,0.990001)).validated()
        val image=if(o.isNull("image")) null else images.importBytes(Base64.decode(o.getString("image"),Base64.DEFAULT))
        return SavedPointer(UUID.randomUUID().toString(),name,design.copy(imageId=image))
    }
}
