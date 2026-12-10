package com.alroy.pointify

import android.os.SystemClock
import androidx.compose.runtime.mutableStateListOf
import com.alroy.pointify.core.PointerDesign

/** Bounded, in-memory editing history. No versions, native requests or persisted images. */
internal class EditorHistory {
    private val past = mutableStateListOf<PointerDesign>()
    private val future = mutableStateListOf<PointerDesign>()
    private var lastFields: List<Boolean>? = null
    private var lastEdit = 0L

    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()

    fun record(
        previous: PointerDesign,
        next: PointerDesign,
        now: Long = SystemClock.elapsedRealtime()
    ) {
        if (previous == next) return
        val fields = changedFields(previous, next)
        if (lastFields != fields || now - lastEdit > GROUP_MS || past.isEmpty()) {
            past.add(previous)
            if (past.size > LIMIT) past.removeAt(0)
        }
        lastFields = fields
        lastEdit = now
        future.clear()
    }

    fun undo(current: PointerDesign): PointerDesign? {
        if (!canUndo) return null
        future.add(current)
        lastFields = null
        return past.removeAt(past.lastIndex)
    }

    fun redo(current: PointerDesign): PointerDesign? {
        if (!canRedo) return null
        past.add(current)
        lastFields = null
        return future.removeAt(future.lastIndex)
    }

    /** Saving establishes a new clean baseline without merging future edits into the previous group. */
    fun checkpoint() {
        lastFields = null
    }

    fun clear() {
        past.clear()
        future.clear()
        lastFields = null
    }

    private fun changedFields(a: PointerDesign, b: PointerDesign) = listOf(
        a.shape != b.shape,
        a.fill != b.fill,
        a.outline != b.outline,
        a.sizeDp != b.sizeDp,
        a.strokeDp != b.strokeDp,
        a.opacity != b.opacity,
        a.hotspotX != b.hotspotX || a.hotspotY != b.hotspotY,
        a.imageId != b.imageId
    )

    private companion object {
        const val LIMIT = 32
        const val GROUP_MS = 400L
    }
}
