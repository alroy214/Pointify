package com.alroy.pointify.core
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.util.UUID

class LocalImages(private val context: Context) {
    private val folder = File(context.filesDir,"pointers").apply { mkdirs() }
    private fun file(id:String):File { require(id.matches(Regex("[a-f0-9-]{36}"))); return File(folder,"$id.png") }
    fun get(id:String?):Bitmap? = id?.let { BitmapFactory.decodeFile(file(it).absolutePath) }
    fun import(uri:Uri):String {
        val bytes=context.contentResolver.openInputStream(uri)?.use { input ->
            val out=java.io.ByteArrayOutputStream(); val buf=ByteArray(8192); var total=0
            while(true) { val n=input.read(buf); if(n<0) break; total+=n; require(total<=8*1024*1024) { "Image exceeds 8 MB" }; out.write(buf,0,n) }; out.toByteArray()
        } ?: error("Image unavailable")
        return importBytes(bytes)
    }
    fun exportBytes(id:String):ByteArray = file(id).let { f ->
        require(f.length()<=8*1024*1024) { "Image exceeds 8 MB" }
        f.readBytes()
    }
    fun remove(id:String) { file(id).delete() }
    fun clearAll():Boolean {
        val children=folder.listFiles() ?: return !folder.exists()
        var success=true
        children.forEach { if(!it.deleteRecursively()) success=false }
        return success
    }
    fun importBytes(bytes:ByteArray):String {
        require(bytes.size<=8*1024*1024) { "Image exceeds 8 MB" }
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outMimeType in listOf("image/png","image/webp","image/jpeg") && bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096) { "Choose PNG, WebP or JPEG up to 4096 pixels" }
        val options=BitmapFactory.Options().apply { inSampleSize=1; while(maxOf(bounds.outWidth,bounds.outHeight)/inSampleSize>512) inSampleSize*=2 }
        val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) ?: error("Invalid image")
        val id=UUID.randomUUID().toString(); val output=file(id)
        try { output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } } catch(e:Exception) { output.delete(); throw e } finally { bitmap.recycle() }
        return id
    }
}
