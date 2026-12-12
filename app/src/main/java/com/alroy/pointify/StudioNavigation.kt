package com.alroy.pointify
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sin

private const val BOTTOM_INDICATOR_BLEND = .22f
private const val RAIL_INDICATOR_BLEND = .25f
private const val NAVIGATION_SCALE_GAIN = .06f
private const val NAVIGATION_TRANSITION_TINT = .12f
private const val NAVIGATION_STRETCH = .42f
private const val BOTTOM_MORPH_FRACTION = .12f
private const val BOTTOM_SPRING_DAMPING = 1f
private const val BOTTOM_SPRING_STIFFNESS = 650f
private const val RAIL_SPRING_DAMPING = .86f
private const val RAIL_SPRING_STIFFNESS = 420f
private const val SEGMENT_CENTER = .5f
private const val MAX_RAIL_WIDTH_SCALE = 1.5f
private val NavigationTrackInset = 6.dp
private val NavigationIndicatorInset = 12.dp
private val RailIndicatorSideInset = NavigationIndicatorInset / 2
private val BottomMorphHeight = 2.dp
private val RailMorphHeight = 4.dp
private val NavigationIconSize = 22.dp
private val NavigationMinTabWidth = 76.dp
private val NavigationTabHeight = 72.dp
private val NavigationRailStep = 72.dp
private val BottomTrackShape = RoundedCornerShape(50)
private val RailTrackShape = RoundedCornerShape(36.dp)
private val BottomIndicatorShape = RoundedCornerShape(50)
private val RailIndicatorShape = RoundedCornerShape(30.dp)
private val NavigationTabShape = RoundedCornerShape(16.dp)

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

/** Stable anchor keys are persisted and used for test tags; never localized. */
internal enum class DetailAnchor(val key: String) {
    Top("top"),
    Shape("shape"),
    Scaling("scaling"),
    Precision("precision"),
    Appearance("appearance"),
    ScalingSettings("scaling_settings"),
    About("about"),
    Backup("backup");

    companion object {
        fun fromKey(key: String?): DetailAnchor? = entries.firstOrNull { it.key == key }
    }
}

// Match the viewport measured by the scroll modifier itself, not display metrics
// or the dimensions of an outer Scaffold. Preserve the natural height of the
// last item and only supply the space necessary for its top to reach the anchor.
// Measure natural section heights once, with ordinary inter-card spacing.
// No section is stretched, and the final scroll extent is the real content end.
@Composable internal fun StudioStageLayout(
    viewport: Int,
    scroll: ScrollState,
    horizontal: androidx.compose.ui.unit.Dp,
    vertical: androidx.compose.ui.unit.Dp,
    spacing: androidx.compose.ui.unit.Dp,
    onGeometry: (StageGeometry) -> Unit,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = Modifier.fillMaxSize().testTag("studio-main-scroll")
            .verticalScroll(scroll).padding(horizontal = horizontal, vertical = vertical)
    ) {
            measurables,
            constraints
        ->
        val children = measurables.map {
            it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        }
        val sizes = children.map { it.height }
        val gap = spacing.roundToPx()
        val stageGeometry = StageGeometry.fromSizes(sizes, gap, vertical.roundToPx(), viewport)
        val width = constraints.constrainWidth(children.maxOfOrNull { it.width } ?: 0)
        val height = constraints.constrainHeight(
            sizes.sum() + gap * (children.size - 1).coerceAtLeast(0)
        )
        layout(width, height) {
            onGeometry(stageGeometry)
            children.forEachIndexed { i, child -> child.placeRelative(0, stageGeometry.anchors[i]) }
        }
    }
}

private data class NavigationMotion(val input: Modifier, val position: Float)

@Composable
private fun navigationMotion(
    animated: Float,
    segment: Dp,
    overflow: Boolean,
    vertical: Boolean,
    select: (Screen) -> Unit
): NavigationMotion {
    val latestSelect by rememberUpdatedState(select)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scroll = rememberScrollState()
    val tabs = glassNavigationOrder()
    var scrub by remember { mutableStateOf<Float?>(null) }
    val input = if (overflow) {
        if (vertical) Modifier.verticalScroll(scroll) else Modifier.horizontalScroll(scroll)
    } else {
        Modifier.pointerInput(segment, rtl, vertical) {
            var target = 0
            fun update(offset: Float) {
                val pixels = segment.toPx()
                val mirrored = rtl && !vertical
                target = navigationIndex(offset, pixels, tabs.size, mirrored)
                scrub = navigationPosition(offset, pixels, tabs.size, mirrored)
            }
            val finish = {
                if (scrub != null) latestSelect(tabs[target])
                scrub = null
            }
            val cancel = { scrub = null }
            if (vertical) {
                detectVerticalDragGestures({ update(it.y) }, finish, cancel) { change, _ ->
                    update(change.position.y)
                }
            } else {
                detectHorizontalDragGestures({ update(it.x) }, finish, cancel) { change, _ ->
                    update(change.position.x)
                }
            }
        }
    }
    return NavigationMotion(
        input,
        (scrub ?: animated).coerceIn(0f, tabs.lastIndex.toFloat())
    )
}

@Composable
internal fun StudioBottomBar(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    transitioningSection: Screen? = null
) {
    val animated by animateFloatAsState(
        progress,
        animationSpec = spring(
            dampingRatio = BOTTOM_SPRING_DAMPING,
            stiffness = BOTTOM_SPRING_STIFFNESS,
            visibilityThreshold = .001f
        ),
        label = "Navigation progress"
    )
    val minWidth = NavigationMinTabWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val tabs = glassNavigationOrder()
    BoxWithConstraints(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        val available = minOf(maxWidth, 560.dp)
        val tabWidth = ((available - NavigationTrackInset * 2) / tabs.size).coerceAtLeast(minWidth)
        val overflow = tabWidth * tabs.size + NavigationTrackInset * 2 > available
        val motion = navigationMotion(animated, tabWidth, overflow, vertical = false, select)
        val tabHeight = NavigationTabHeight * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
        Box(
            Modifier.width(
                available
            ).shadow(3.dp, BottomTrackShape)
                .studioGlassSurface(BottomTrackShape).clip(BottomTrackShape)
                .padding(NavigationTrackInset)
        ) {
            Box(Modifier.testTag("navigation-track").then(motion.input)) {
                val position = motion.position
                StudioBottomIndicator(position, tabWidth, tabHeight)
                Row {
                    tabs.forEach { tab ->
                        StudioNavigationTab(
                            tab,
                            position,
                            activeSection,
                            select,
                            expand,
                            Modifier.width(tabWidth).height(tabHeight),
                            transitioning = transitioningSection == tab
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioBottomIndicator(position: Float, tabWidth: Dp, tabHeight: Dp) {
    val morph = sin((position % 1f) * Math.PI).toFloat()
    val color = lerp(
        MaterialTheme.colorScheme.secondaryContainer,
        MaterialTheme.colorScheme.primaryContainer,
        BOTTOM_INDICATOR_BLEND * morph
    )
    val pillWidth = (tabWidth - NavigationIndicatorInset) *
        (1f - NAVIGATION_STRETCH * BOTTOM_MORPH_FRACTION * morph)
    val pillHeight = tabHeight - NavigationIndicatorInset + BottomMorphHeight * morph
    Box(
        Modifier.offset(
            x = tabWidth * position + (tabWidth - pillWidth) / 2,
            y = (tabHeight - pillHeight) / 2
        ).width(pillWidth).height(pillHeight)
            .testTag("navigation-indicator")
            .studioGlassIndicator(BottomIndicatorShape, color)
    )
}

@Composable
private fun NavGlyph(screen: Screen) {
    val icon = when (screen) {
        Screen.Home -> R.drawable.ic_action_nav_home
        Screen.Library -> R.drawable.ic_action_nav_library
        Screen.Editor -> R.drawable.ic_action_nav_editor
        Screen.Settings -> R.drawable.ic_action_nav_settings
        Screen.Community -> R.drawable.ic_action_nav_community
    }
    StudioVectorIcon(icon, NavigationIconSize)
}

@Composable
internal fun StudioRail(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    transitioningSection: Screen? = null
) {
    val animated by animateFloatAsState(
        progress,
        animationSpec = spring(
            dampingRatio = RAIL_SPRING_DAMPING,
            stiffness = RAIL_SPRING_STIFFNESS,
            visibilityThreshold = .001f
        ),
        label = "Navigation progress"
    )
    val tabs = glassNavigationOrder()
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val step = NavigationRailStep * fontScale.coerceAtMost(1.6f)
    BoxWithConstraints(
        Modifier.width(120.dp * fontScale.coerceAtMost(MAX_RAIL_WIDTH_SCALE)).fillMaxHeight()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
            .padding(4.dp),
        contentAlignment = Alignment.Center
    ) {
        val available = minOf(maxHeight, step * tabs.size + NavigationTrackInset * 2)
        val overflow = step * tabs.size + NavigationTrackInset * 2 > available
        val motion = navigationMotion(animated, step, overflow, vertical = true, select)
        Box(
            Modifier.fillMaxWidth().height(available)
                .shadow(3.dp, RailTrackShape)
                .studioGlassSurface(RailTrackShape).clip(RailTrackShape)
                .testTag("navigation-rail-glass").padding(NavigationTrackInset)
        ) {
            Box(Modifier.fillMaxWidth().testTag("navigation-rail-track").then(motion.input)) {
                val position = motion.position
                val morph = sin((position % 1f) * Math.PI).toFloat()
                val color = lerp(
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.secondaryContainer,
                    RAIL_INDICATOR_BLEND * morph
                )
                val pillHeight = step - NavigationIndicatorInset + RailMorphHeight * morph
                Box(
                    Modifier.offset(y = step * position + (step - pillHeight) / 2)
                        .railIndicatorFrame(pillHeight)
                        .testTag("navigation-rail-indicator")
                        .studioGlassIndicator(RailIndicatorShape, color)
                )
                Column {
                    tabs.forEach { tab ->
                        StudioNavigationTab(
                            tab,
                            position,
                            activeSection,
                            select,
                            expand,
                            Modifier.fillMaxWidth().height(step),
                            transitioning = transitioningSection == tab
                        )
                    }
                }
            }
        }
    }
}

private fun Modifier.railIndicatorFrame(height: Dp): Modifier =
    padding(horizontal = RailIndicatorSideInset).fillMaxWidth().height(height)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StudioNavigationTab(
    tab: Screen,
    animated: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    modifier: Modifier,
    transitioning: Boolean
) {
    val palette = MaterialTheme.colorScheme
    val weight = (1f - abs(animated - glassNavigationOrder().indexOf(tab))).coerceIn(0f, 1f)
    val color = if (transitioning) {
        palette.primary
    } else {
        lerp(
            palette.onSurfaceVariant,
            palette.onSurface,
            weight
        )
    }
    val transitionMark = if (transitioning) {
        Modifier.background(
            palette.primary.copy(alpha = NAVIGATION_TRANSITION_TINT),
            NavigationTabShape
        )
            .testTag("navigation-transition-" + tab.name)
    } else {
        Modifier
    }
    val interaction = remember { MutableInteractionSource() }
    val feedback = navigationFeedback(interaction)
    Column(
        modifier.clip(NavigationTabShape)
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                role = Role.Tab,
                onClick = { select(tab) },
                onDoubleClick = { expand(tab) },
                onLongClick = { expand(tab) },
                onLongClickLabel = stringResource(R.string.ui_expand)
            )
            .testTag("nav-" + tab.name)
            .semantics { selected = activeSection == tab }
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            transitionMark.graphicsLayer {
                scaleX = (1f + NAVIGATION_SCALE_GAIN * weight) * feedback
                scaleY = scaleX
                translationY = -(0.5.dp.toPx() * weight)
            }
        ) {
            CompositionLocalProvider(LocalContentColor provides color) { NavGlyph(tab) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(tab.titleRes),
            style = MaterialTheme.typography.labelMedium,
            color = color,
            fontWeight = if (activeSection == tab) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
