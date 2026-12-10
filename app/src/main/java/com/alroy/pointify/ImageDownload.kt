package com.alroy.pointify

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore

internal fun downloadSharedImage(context: Context, source: Uri) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "Pointify.png")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val destination = requireNotNull(
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    )
    var completed = false
    try {
        requireNotNull(resolver.openInputStream(source)).use { input ->
            requireNotNull(resolver.openOutputStream(destination)).use { output ->
                input.copyTo(output)
            }
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        check(resolver.update(destination, values, null, null) == 1)
        completed = true
    } finally {
        if (!completed) resolver.delete(destination, null, null)
    }
}
