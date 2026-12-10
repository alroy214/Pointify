package com.alroy.pointify
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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
private const val NAVIGATION_SCALE_GAIN = .09f
private val NavigationTrackInset = 6.dp
private val NavigationPillInset = 4.dp
private val NavigationMinTabWidth = 76.dp
private val NavigationTabHeight = 70.dp
private val NavigationRailStep = 72.dp
private val NavigationTrackShape = RoundedCornerShape(26.dp)
private val NavigationTabShape = RoundedCornerShape(22.dp)
private const val GLASS_TOP_TINT = .16f
private const val GLASS_BOTTOM_TINT = .06f
private const val GLASS_EDGE_ALPHA = .18f
private const val MAX_RAIL_WIDTH_SCALE = 1.5f
private const val GLASS_PILL_EDGE_ALPHA = .16f
private const val GLASS_PILL_HIGHLIGHT = .10f

/** A durable tint and edge, not a backdrop blur or screenshot of other content. */
@Composable
private fun Modifier.navigationGlass(shape: Shape): Modifier {
    val color = MaterialTheme.colorScheme
    return background(
        Brush.verticalGradient(
            listOf(
                lerp(color.surfaceContainerHigh, color.primary, GLASS_TOP_TINT),
                color.surfaceContainer,
                lerp(color.surfaceContainerLow, color.primary, GLASS_BOTTOM_TINT)
            )
        ),
        shape
    ).border(
        1.dp,
        Brush.verticalGradient(
            listOf(color.onSurface.copy(alpha = GLASS_EDGE_ALPHA), color.outlineVariant)
        ),
        shape
    )
}

@Composable
private fun Modifier.navigationPill(color: Color): Modifier = background(
    Brush.verticalGradient(
        listOf(
            lerp(color, MaterialTheme.colorScheme.surfaceContainerHighest, GLASS_PILL_HIGHLIGHT),
            color
        )
    ),
    NavigationTabShape
).border(
    .5.dp,
    MaterialTheme.colorScheme.onSurface.copy(alpha = GLASS_PILL_EDGE_ALPHA),
    NavigationTabShape
)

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

internal enum class Screen(@StringRes val titleRes: Int) {
    Home(R.string.ui_home),
    Library(R.string.ui_pointers),
    Editor(R.string.ui_customize),
    Settings(R.string.ui_settings)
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
    val tabs = Screen.entries
    var scrub by remember { mutableStateOf<Screen?>(null) }
    val input = if (overflow) {
        if (vertical) Modifier.verticalScroll(scroll) else Modifier.horizontalScroll(scroll)
    } else {
        Modifier.pointerInput(segment, rtl, vertical) {
            fun update(offset: Float) {
                scrub = tabs[navigationIndex(offset, segment.toPx(), tabs.size, rtl && !vertical)]
            }
            val finish = {
                scrub?.let(latestSelect)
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
        (scrub?.ordinal?.toFloat() ?: animated).coerceIn(0f, tabs.lastIndex.toFloat())
    )
}

@Composable
internal fun StudioBottomBar(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit
) {
    val animated by animateFloatAsState(
        progress,
        animationSpec = spring(dampingRatio = .9f, stiffness = 380f, visibilityThreshold = .001f),
        label = "Navigation progress"
    )
    val minWidth = NavigationMinTabWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val tabs = Screen.entries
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
            ).navigationGlass(NavigationTrackShape).clip(NavigationTrackShape)
                .padding(NavigationTrackInset)
        ) {
            Box(Modifier.testTag("navigation-track").then(motion.input)) {
                val position = motion.position
                val morph = sin((position % 1f) * Math.PI).toFloat()
                val color = lerp(
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.primaryContainer,
                    BOTTOM_INDICATOR_BLEND * morph
                )
                Box(
                    Modifier.offset(
                        x = tabWidth * position + NavigationPillInset,
                        y = NavigationPillInset
                    )
                        .width(
                            tabWidth - NavigationPillInset * 2
                        ).height(tabHeight - NavigationPillInset * 2)
                        .testTag("navigation-indicator").navigationPill(color)
                )
                Row {
                    tabs.forEach { tab ->
                        StudioNavigationTab(
                            tab,
                            position,
                            activeSection,
                            select,
                            expand,
                            Modifier.width(tabWidth).height(tabHeight)
                        )
                    }
                }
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
    }
    StudioVectorIcon(icon, StudioDimensions.NavigationIcon)
}

@Composable
internal fun StudioRail(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit
) {
    val animated by animateFloatAsState(
        progress,
        animationSpec = spring(dampingRatio = .9f, stiffness = 380f, visibilityThreshold = .001f),
        label = "Navigation progress"
    )
    val tabs = Screen.entries
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val step = NavigationRailStep * fontScale.coerceAtMost(1.6f)
    BoxWithConstraints(
        Modifier.width(88.dp * fontScale.coerceAtMost(MAX_RAIL_WIDTH_SCALE)).fillMaxHeight()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
            .padding(4.dp),
        contentAlignment = Alignment.Center
    ) {
        val available = minOf(maxHeight, step * tabs.size + NavigationTrackInset * 2)
        val overflow = step * tabs.size + NavigationTrackInset * 2 > available
        val motion = navigationMotion(animated, step, overflow, vertical = true, select)
        Box(
            Modifier.fillMaxWidth().height(available)
                .navigationGlass(NavigationTrackShape).clip(NavigationTrackShape)
                .padding(NavigationTrackInset)
        ) {
            Box(Modifier.fillMaxWidth().testTag("navigation-rail-track").then(motion.input)) {
                val position = motion.position
                val morph = sin((position % 1f) * Math.PI).toFloat()
                val color = lerp(
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.secondaryContainer,
                    RAIL_INDICATOR_BLEND * morph
                )
                Box(
                    Modifier.offset(y = step * position + NavigationPillInset)
                        .fillMaxWidth().padding(horizontal = NavigationPillInset)
                        .height(step - NavigationPillInset * 2)
                        .testTag("navigation-rail-indicator").navigationPill(color)
                )
                Column {
                    tabs.forEach { tab ->
                        StudioNavigationTab(
                            tab,
                            position,
                            activeSection,
                            select,
                            expand,
                            Modifier.fillMaxWidth().height(step)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StudioNavigationTab(
    tab: Screen,
    animated: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    modifier: Modifier
) {
    val palette = MaterialTheme.colorScheme
    val weight = (1f - abs(animated - tab.ordinal)).coerceIn(0f, 1f)
    val color = lerp(palette.onSurfaceVariant, palette.onSurface, weight)
    Column(
        modifier.clip(NavigationTabShape)
            .combinedClickable(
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
            Modifier.graphicsLayer {
                scaleX = 1f + NAVIGATION_SCALE_GAIN * weight
                scaleY = scaleX
            }
        ) {
            CompositionLocalProvider(LocalContentColor provides color) { NavGlyph(tab) }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            stringResource(tab.titleRes),
            style = MaterialTheme.typography.labelMedium,
            color = color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
