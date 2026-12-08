package com.alroy.pointify
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private const val PILL_CORNER_PERCENT = 50
private const val BOTTOM_INDICATOR_BLEND = .22f
private const val RAIL_INDICATOR_BLEND = .25f
private val RailTrackPadding = 6.dp
private val RailTabHeight = 72.dp
private const val NAVIGATION_SCALE_GAIN = .06f
private const val NAVIGATION_HOVER_SCALE = .04f
private const val NAVIGATION_PRESS_SCALE = .93f
private const val NAVIGATION_STRETCH = .42f
private const val BOTTOM_MORPH_FRACTION = .12f
private const val NAVIGATION_SPRING_DAMPING = .86f
private const val NAVIGATION_SPRING_STIFFNESS = 420f
private const val BOTTOM_SPRING_STIFFNESS = 650f
private const val BOTTOM_SPRING_DAMPING = 1f
private const val NAVIGATION_SEGMENT_CENTER = .5f

internal enum class Screen(@StringRes val titleRes: Int) {
    Home(R.string.ui_home),
    Library(R.string.ui_pointers),
    Editor(R.string.ui_customize),
    Settings(R.string.ui_settings),
    Community(R.string.community_host_title)
}

// Both the Home stage order and navigation tabs use the same variant-specific list.
internal val navigationScreens: List<Screen>
    get() = navigationOrder(communityPage != null)

internal fun navigationOrder(communityEnabled: Boolean): List<Screen> = if (communityEnabled) {
    listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Community, Screen.Settings)
} else {
    listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Settings)
}

/** Stable anchor keys are persisted and used for test tags; never localized. */
internal enum class DetailAnchor(val key: String) {
    Top("top"),
    Shape("shape"),
    Scaling("scaling"),
    Precision("precision"),
    Appearance("appearance"),
    About("about");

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StudioBottomBar(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit
) {
    var scrubPosition by remember { mutableStateOf<Float?>(null) }
    val animated by animateFloatAsState(
        scrubPosition ?: progress,
        animationSpec = if (scrubPosition != null) {
            snap()
        } else {
            spring(
                dampingRatio = BOTTOM_SPRING_DAMPING,
                stiffness = BOTTOM_SPRING_STIFFNESS,
                visibilityThreshold = .001f
            )
        },
        label = "Navigation progress"
    )
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        // The glass, indicator and equal-weight tabs share the very same inset track.
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)
                .testTag("navigation-track")
                .navigationScrub({ scrubPosition = it }, select)
        ) {
            Box(
                Modifier.matchParentSize()
                    .shadow(3.dp, RoundedCornerShape(PILL_CORNER_PERCENT))
                    .studioGlassSurface(RoundedCornerShape(PILL_CORNER_PERCENT))
            )
            val position = (scrubPosition ?: animated).coerceIn(
                0f,
                navigationScreens.lastIndex.toFloat()
            )
            BottomGlassIndicator(position, maxWidth / navigationScreens.size)
            BottomNavigationTabs(position, activeSection, select, expand)
        }
    }
}

@Composable
private fun BottomGlassIndicator(position: Float, segment: androidx.compose.ui.unit.Dp) {
    val indicator = MaterialTheme.colorScheme.secondaryContainer
    val morph = sin((position % 1f) * Math.PI).toFloat()
    val available = (segment - 12.dp).coerceAtLeast(0.dp)
    val base = available
    val pill = base * (1f - NAVIGATION_STRETCH * BOTTOM_MORPH_FRACTION * morph)
    val height = 60.dp + 2.dp * morph
    Box(
        Modifier.offset(
            x = segment * position + (segment - pill) / 2,
            y = (72.dp - height) / 2
        )
            .width(
                pill
            ).height(
                height
            ).testTag(
                "navigation-indicator"
            ).studioGlassIndicator(
                RoundedCornerShape(PILL_CORNER_PERCENT),
                lerp(
                    indicator,
                    MaterialTheme.colorScheme.primaryContainer,
                    BOTTOM_INDICATOR_BLEND * morph
                )
            )
    )
}

/** Scrub the indicator continuously; commit one existing navigation action on release. */
@Composable
private fun Modifier.navigationScrub(
    onPosition: (Float?) -> Unit,
    select: (Screen) -> Unit
): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val updatePosition by rememberUpdatedState(onPosition)
    val onSelect by rememberUpdatedState(select)
    val screens = navigationScreens
    return pointerInput(rtl, screens) {
        var target = 0f
        fun update(x: Float) {
            val fraction = x / size.width.coerceAtLeast(1)
            val logical = if (rtl) 1f - fraction else fraction
            target = (logical * screens.size - NAVIGATION_SEGMENT_CENTER).coerceIn(
                0f,
                screens.lastIndex.toFloat()
            )
            updatePosition(target)
        }
        detectHorizontalDragGestures(
            onDragStart = { update(it.x) },
            onDragEnd = {
                onSelect(screens[target.roundToInt()])
                updatePosition(null)
            },
            onDragCancel = { updatePosition(null) }
        ) { change, _ -> update(change.position.x) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BottomNavigationTabs(
    animated: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit
) {
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    val active = MaterialTheme.colorScheme.onSecondaryContainer
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        navigationScreens.forEachIndexed { index, section ->
            val selected = section == activeSection
            val weight = (1f - abs(animated - index)).coerceIn(0f, 1f)
            val interaction = remember { MutableInteractionSource() }
            val feedback = navigationFeedback(interaction)
            Column(
                Modifier.weight(1f).height(72.dp).clip(RoundedCornerShape(16.dp))
                    .combinedClickable(interactionSource = interaction, indication = null,
                        role = Role.Tab, onClick = {
                        select(section)
                    }, onDoubleClick = {
                        expand(section)
                    }, onLongClick = {
                        expand(section)
                    }, onLongClickLabel = stringResource(R.string.ui_expand))
                    .testTag("nav-" + section.name).semantics { this.selected = selected },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.graphicsLayer {
                        scaleX = (1f + NAVIGATION_SCALE_GAIN * weight) * feedback
                        scaleY = scaleX
                        translationY = -(0.5.dp.toPx() * weight)
                    }
                ) {
                    CompositionLocalProvider(
                        LocalContentColor provides lerp(idle, active, weight)
                    ) {
                        NavGlyph(section)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(section.titleRes),
                    style = MaterialTheme.typography.labelMedium,
                    color = lerp(idle, MaterialTheme.colorScheme.onSurface, weight),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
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
    StudioVectorIcon(icon, 22.dp)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StudioRail(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit
) {
    var scrubPosition by remember { mutableStateOf<Float?>(null) }
    val animated by animateFloatAsState(
        scrubPosition ?: progress,
        animationSpec = if (scrubPosition != null) {
            snap()
        } else {
            spring(
                dampingRatio = NAVIGATION_SPRING_DAMPING,
                stiffness = NAVIGATION_SPRING_STIFFNESS,
                visibilityThreshold = .001f
            )
        },
        label = "Navigation progress"
    )
    val active = MaterialTheme.colorScheme.primaryContainer
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.width(
            88.dp
        ).fillMaxHeight().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)
        )
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.width(80.dp)
                    .testTag("navigation-rail-track")
                    .shadow(3.dp, RoundedCornerShape(PILL_CORNER_PERCENT))
                    .studioGlassSurface(RoundedCornerShape(PILL_CORNER_PERCENT))
                    .padding(RailTrackPadding)
                    .railScrub({ scrubPosition = it }, select)
            ) {
                val position = (scrubPosition ?: animated)
                    .coerceIn(0f, navigationScreens.lastIndex.toFloat())
                RailGlassIndicator(position, active)
                RailNavigationTabs(position, activeSection, select, expand)
            }
        }
    }
}

/** Drag on the rail previews the continuous position and commits on release. */
@Composable
private fun Modifier.railScrub(
    onPosition: (Float?) -> Unit,
    select: (Screen) -> Unit
): Modifier {
    val updatePosition by rememberUpdatedState(onPosition)
    val onSelect by rememberUpdatedState(select)
    val screens = navigationScreens
    return pointerInput(screens) {
        var target = 0f
        fun update(y: Float) {
            target = (y / size.height.coerceAtLeast(1) * screens.size -
                NAVIGATION_SEGMENT_CENTER).coerceIn(0f, screens.lastIndex.toFloat())
            updatePosition(target)
        }
        detectVerticalDragGestures(
            onDragStart = { update(it.y) },
            onDragEnd = {
                onSelect(screens[target.roundToInt()])
                updatePosition(null)
            },
            onDragCancel = { updatePosition(null) }
        ) { change, _ -> update(change.position.y) }
    }
}

@Composable
private fun RailGlassIndicator(position: Float, active: androidx.compose.ui.graphics.Color) {
    val morph = sin((position % 1f) * Math.PI).toFloat()
    val height = 60.dp + 4.dp * morph
    Box(
        Modifier.fillMaxWidth()
            .offset(y = RailTabHeight * position + (RailTabHeight - height) / 2)
            .height(height)
            .testTag("navigation-rail-indicator")
            .studioGlassIndicator(
                RoundedCornerShape(PILL_CORNER_PERCENT),
                lerp(
                    active,
                    MaterialTheme.colorScheme.secondaryContainer,
                    RAIL_INDICATOR_BLEND * morph
                )
            )
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailNavigationTabs(
    animated: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit
) {
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    val selected = MaterialTheme.colorScheme.onPrimaryContainer
    Column {
        navigationScreens.forEachIndexed { index, s ->
            val isSelected = activeSection == s
            val weight = (1f - kotlin.math.abs(animated - index)).coerceIn(0f, 1f)
            val interaction = remember { MutableInteractionSource() }
            val feedback = navigationFeedback(interaction)
            CompositionLocalProvider(
                LocalContentColor provides lerp(idle, selected, weight)
            ) {
                Column(
                    Modifier.fillMaxWidth().height(RailTabHeight).clip(RoundedCornerShape(24.dp))
                        .combinedClickable(interactionSource = interaction, indication = null,
                            role = Role.Tab, onClick = {
                            select(s)
                        }, onDoubleClick = {
                            expand(s)
                        }, onLongClick = {
                            expand(s)
                        }, onLongClickLabel = stringResource(R.string.ui_expand))
                        .testTag("nav-" + s.name).semantics {
                            this.selected = isSelected
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        Modifier.graphicsLayer {
                            scaleX = (1f + NAVIGATION_SCALE_GAIN * weight) * feedback
                            scaleY = scaleX
                            translationY = -(0.5.dp.toPx() * weight)
                        }
                    ) { NavGlyph(s) }
                    Text(
                        stringResource(s.titleRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = LocalContentColor.current,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun navigationFeedback(interaction: MutableInteractionSource): Float {
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) NAVIGATION_PRESS_SCALE else if (hovered) 1f + NAVIGATION_HOVER_SCALE else 1f,
        animationSpec = spring(stiffness = NAVIGATION_SPRING_STIFFNESS),
        label = "Navigation interaction"
    )
    return scale
}
