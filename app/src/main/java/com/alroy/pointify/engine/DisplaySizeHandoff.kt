package com.alroy.pointify.engine

/** Keeps unknown OEM handoff samples from replacing the last correctly sized cursor. */
internal class DisplaySizeHandoff(private val knownSizes: Map<Int, Int>) {
    private var appliedSize: Int? = null
    private var appliedRevision: Long? = null
    private var pendingDisplay: Int? = null

    fun next(displayId: Int, nativeRevision: Long): Int? {
        val size = knownSizes[displayId]
        val sameRevision = appliedRevision == nativeRevision
        return when {
            size == null || (sameRevision && appliedSize == size) -> {
                pendingDisplay = null
                null
            }
            appliedSize != null && sameRevision && pendingDisplay != displayId -> {
                pendingDisplay = displayId
                null
            }
            else -> size
        }
    }

    fun submitted(size: Int, nativeRevision: Long) {
        appliedSize = size
        appliedRevision = nativeRevision
        pendingDisplay = null
    }
}
