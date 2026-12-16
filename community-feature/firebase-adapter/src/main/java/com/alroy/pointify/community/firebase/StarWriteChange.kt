package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.DesignSocialState

internal data class StarWriteChange(val result: DesignSocialState, val delta: Long)

internal fun starWriteChange(
    designId: String,
    creator: String,
    viewer: String,
    rating: Int,
    current: Boolean,
    requested: Boolean,
): StarWriteChange {
    val delta = when {
        current == requested -> 0L
        requested -> 1L
        else -> -1L
    }
    val confirmed = checkedRating(rating.toLong() + delta)
    return StarWriteChange(DesignSocialState(designId, creator, viewer, confirmed, requested), delta)
}
