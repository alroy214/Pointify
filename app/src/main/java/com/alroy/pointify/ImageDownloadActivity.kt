package com.alroy.pointify

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHARED_IMAGE_PATH_SEGMENTS = 3

/** Internal, explicit share-sheet action. Never creates a file merely by sharing. */
class ImageDownloadActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = intent.data
        if (savedInstanceState != null || source == null || !isOwnedImage(source)) {
            finish()
            return
        }
        lifecycleScope.launch {
            val saved = recoverOperation(onFailure = { false }) {
                withContext(Dispatchers.IO) {
                    downloadSharedImage(applicationContext, source)
                }
                true
            }
            Toast.makeText(
                this@ImageDownloadActivity,
                if (saved) R.string.editor_download_saved else R.string.status_export_failed,
                Toast.LENGTH_SHORT
            ).show()
            finish()
        }
    }

    private fun isOwnedImage(uri: Uri): Boolean {
        val parts = uri.pathSegments
        return uri.scheme == "content" && uri.authority == "$packageName.profiles" &&
            parts.size == SHARED_IMAGE_PATH_SEGMENTS && parts[0] == "profiles" &&
            parts[1].matches(Regex("[a-f0-9-]{36}")) && parts[2] == "Pointify.png"
    }
}

private fun downloadSharedImage(context: Context, source: Uri) {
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
