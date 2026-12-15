package com.alroy.pointify

import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Explicit local save. Never applies a pointer or changes the editor draft. */
internal class NativeCommunityFavorites(
    private val store: StudioStore,
    private val images: LocalImages
) {
    private val mutex = Mutex()

    suspend fun setFavorite(
        id: String,
        favorite: Boolean,
        download: suspend () -> DownloadedDesign
    ): Boolean = mutex.withLock {
        val localId = communityLocalId(id)
        val existing = store.states.first().saved.any { it.id == localId }
        if (!favorite || existing) {
            localId in store.changeAndRead { current ->
                val favorites = if (favorite && current.saved.any { it.id == localId }) {
                    current.favorites + localId
                } else {
                    current.favorites - localId
                }
                current.copy(favorites = favorites)
            }.favorites
        } else {
            val remote = download()
            require(remote.id == id)
            save(remote, localId)
        }
    }

    private suspend fun save(remote: DownloadedDesign, localId: String): Boolean {
        val pointer = remote.payload.pointer.toNativePointer()
        val expert = remote.payload.expertMedia
        // SavedPointer has no animated slot; do not silently save GIFs as a static/vector cursor.
        require(expert?.mime != "image/gif") { "Use the animated preview to review this cursor" }
        var imageId: String? = null
        var retained = false
        return try {
            withContext(Dispatchers.IO) {
                val bytes = expert?.bytesCopy()?.also { expert.validateExpertAsset(it) }
                    ?: remote.payload.imageCopy()
                imageId = bytes?.let(images::importBytes)
            }
            withContext(NonCancellable) {
                val committed = store.changeAndRead { current ->
                    if (current.saved.any { it.id == localId }) {
                        current.copy(favorites = current.favorites + localId)
                    } else {
                        val names = current.saved.map { it.name }.toSet()
                        val name = uniqueImportedDesignName(remote.title, names)
                        val saved = SavedPointer(localId, name, pointer.copy(imageId = imageId))
                        current.copy(
                            saved = current.saved + saved,
                            favorites = current.favorites + localId
                        )
                    }
                }
                retained = store.states.first().saved.any {
                    it.id == localId && it.design.imageId == imageId
                }
                localId in committed.favorites
            }
        } finally {
            if (!retained) {
                withContext(NonCancellable + Dispatchers.IO) {
                    imageId?.let(images::remove)
                }
            }
        }
    }
}

internal fun communityLocalId(id: String): String {
    val key = ("pointify-community-preview:" + id).toByteArray(Charsets.UTF_8)
    return UUID.nameUUIDFromBytes(key).toString()
}
