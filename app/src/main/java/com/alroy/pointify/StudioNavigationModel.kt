package com.alroy.pointify

import androidx.annotation.StringRes

private const val SEGMENT_CENTER = .5f

internal fun navigationIndex(
    offset: Float,
    segment: Float,
    count: Int,
    mirrored: Boolean = false
): Int {
    require(segment > 0f && count > 0)
    val cell = (offset / segment).toInt().coerceIn(0, count - 1)
    return if (mirrored) count - 1 - cell else cell
}

internal fun navigationPosition(
    offset: Float,
    segment: Float,
    count: Int,
    mirrored: Boolean = false
): Float {
    require(segment > 0f && count > 0)
    val fraction = offset / segment
    val logical = if (mirrored) count - fraction else fraction
    return (logical - SEGMENT_CENTER).coerceIn(0f, (count - 1).toFloat())
}

internal enum class Screen(@StringRes val titleRes: Int) {
    Home(R.string.ui_home),
    Library(R.string.ui_pointers),
    Editor(R.string.ui_customize),
    Settings(R.string.ui_settings),
    Community(R.string.ui_community_tab)
}

internal val homeSections = listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Settings)

internal fun glassNavigationOrder(communityEnabled: Boolean = COMMUNITY_TABLET_ENABLED) =
    if (communityEnabled) {
        homeSections.dropLast(1) + listOf(Screen.Community, Screen.Settings)
    } else {
        homeSections
    }

internal fun glassNavigationProgress(progress: Float, communityEnabled: Boolean) =
    if (communityEnabled && progress > 2f) 2f + (progress - 2f) * 2f else progress

/** Explicit rail navigation owns the indicator; manual Home scrolling tracks the viewport. */
internal fun studioIndicatorTarget(
    presentationPage: Screen,
    scrollProgress: Float,
    requestedSection: Screen?,
    communityEnabled: Boolean = COMMUNITY_TABLET_ENABLED
): Float {
    val page = requestedSection ?: presentationPage
    return if (page == Screen.Home && requestedSection == null) {
        glassNavigationProgress(scrollProgress, communityEnabled)
    } else {
        glassNavigationOrder(communityEnabled).indexOf(page).coerceAtLeast(0).toFloat()
    }
}

private const val SECTION_SCROLL_MIN_MILLIS = 240
private const val SECTION_SCROLL_DISTANCE_BUDGET_MILLIS = 100

/** Distance is relative to this measured viewport's scroll range, not device pixels. */
internal fun sectionScrollDurationMillis(start: Int, target: Int, maxScroll: Int): Int {
    val distance = kotlin.math.abs(target.toLong() - start)
    val range = maxScroll.coerceAtLeast(1).toLong()
    return SECTION_SCROLL_MIN_MILLIS +
        (distance.coerceAtMost(range) * SECTION_SCROLL_DISTANCE_BUDGET_MILLIS / range).toInt()
}
