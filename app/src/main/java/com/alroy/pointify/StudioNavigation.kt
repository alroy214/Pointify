package com.alroy.pointify
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.LaunchedEffect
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
private const val MAX_RAIL_WIDTH_SCALE = 1.5f
private val NavigationTrackInset = 6.dp
private val NavigationIndicatorInset = 12.dp
private val RailIndicatorSideInset = NavigationIndicatorInset / 2
private val BottomMorphHeight = 2.dp
private val RailMorphHeight = 4.dp
private val NavigationIconSize = 22.dp
private val NavigationIconSlot = 26.dp
private val NavigationMinTabWidth = 76.dp
private val NavigationMinTabWidthWithAccount = 52.dp
private val NavigationTabHeight = 72.dp
private val NavigationRailStep = 72.dp
private val BottomTrackShape = RoundedCornerShape(50)
private val RailTrackShape = RoundedCornerShape(36.dp)
private val BottomIndicatorShape = RoundedCornerShape(50)
private val RailIndicatorShape = RoundedCornerShape(30.dp)
private val NavigationTabShape = RoundedCornerShape(16.dp)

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
    targetProgress: Float,
    segment: Dp,
    overflow: Boolean,
    vertical: Boolean,
    tabs: List<Screen>,
    select: (Screen) -> Unit
): NavigationMotion {
    val latestSelect by rememberUpdatedState(select)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scroll = rememberScrollState()
    val damping = if (vertical) RAIL_SPRING_DAMPING else BOTTOM_SPRING_DAMPING
    val stiffness = if (vertical) RAIL_SPRING_STIFFNESS else BOTTOM_SPRING_STIFFNESS
    val indicator = remember { Animatable(targetProgress, visibilityThreshold = .001f) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var releasedAt by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(targetProgress, releasedAt) {
        val release = releasedAt
        if (release != null) {
            // Transfer ownership of the displayed position before ending drag feedback.
            indicator.snapTo(release)
            releasedAt = null
        } else {
            indicator.animateTo(
                targetProgress,
                spring(dampingRatio = damping, stiffness = stiffness)
            )
        }
    }
    val input = if (overflow) {
        if (vertical) Modifier.verticalScroll(scroll) else Modifier.horizontalScroll(scroll)
    } else {
        Modifier.pointerInput(segment, rtl, vertical, tabs) {
            var target = 0
            fun update(offset: Float) {
                val pixels = segment.toPx()
                val mirrored = rtl && !vertical
                target = navigationIndex(offset, pixels, tabs.size, mirrored)
                scrub = navigationPosition(offset, pixels, tabs.size, mirrored)
            }
            val finish = {
                val position = scrub
                if (position != null) {
                    releasedAt = position
                    latestSelect(tabs[target])
                }
                scrub = null
            }
            val cancel = {
                scrub?.let { releasedAt = it }
                scrub = null
            }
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
        (scrub ?: releasedAt ?: indicator.value).coerceIn(0f, tabs.lastIndex.toFloat())
    )
}

@Composable
internal fun StudioBottomBar(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    transitioningSection: Screen? = null,
    accountAvatar: (@Composable () -> Unit)? = null
) {
    val baseWidth = if (accountAvatar ==
        null
    ) {
        NavigationMinTabWidth
    } else {
        NavigationMinTabWidthWithAccount
    }
    val minWidth = baseWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val tabs = glassNavigationOrder(includeAccount = accountAvatar != null)
    BoxWithConstraints(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        val available = minOf(maxWidth, 560.dp)
        val tabWidth = ((available - NavigationTrackInset * 2) / tabs.size).coerceAtLeast(minWidth)
        val overflow = tabWidth * tabs.size + NavigationTrackInset * 2 > available
        val motion = navigationMotion(progress, tabWidth, overflow, vertical = false, tabs, select)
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
                    StudioNavigationTabs(
                        tabs,
                        position,
                        activeSection,
                        select,
                        expand,
                        Modifier.width(tabWidth).height(tabHeight),
                        transitioningSection,
                        accountAvatar
                    )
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
        Screen.Community, Screen.Account -> R.drawable.ic_action_nav_community
    }
    StudioVectorIcon(icon, NavigationIconSize)
}

@Composable
internal fun StudioRail(
    progress: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    transitioningSection: Screen? = null,
    accountAvatar: (@Composable () -> Unit)? = null
) {
    val tabs = glassNavigationOrder(includeAccount = accountAvatar != null)
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val step = NavigationRailStep * fontScale.coerceAtMost(1.6f)
    BoxWithConstraints(
        Modifier.width(120.dp * fontScale.coerceAtMost(MAX_RAIL_WIDTH_SCALE)).fillMaxHeight()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        val available = minOf(maxHeight, step * tabs.size + NavigationTrackInset * 2)
        val overflow = step * tabs.size + NavigationTrackInset * 2 > available
        val motion = navigationMotion(progress, step, overflow, vertical = true, tabs, select)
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
                    StudioNavigationTabs(
                        tabs,
                        position,
                        activeSection,
                        select,
                        expand,
                        Modifier.fillMaxWidth().height(step),
                        transitioningSection,
                        accountAvatar
                    )
                }
            }
        }
    }
}

private fun Modifier.railIndicatorFrame(height: Dp): Modifier =
    padding(horizontal = RailIndicatorSideInset).fillMaxWidth().height(height)

@Composable
private fun StudioNavigationTabs(
    tabs: List<Screen>,
    animated: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    modifier: Modifier,
    transitioningSection: Screen?,
    accountAvatar: (@Composable () -> Unit)?
) {
    tabs.forEachIndexed { index, tab ->
        val glyph: @Composable () -> Unit =
            if (tab == Screen.Account &&
                accountAvatar != null
            ) {
                accountAvatar
            } else {
                ({ NavGlyph(tab) })
            }
        StudioNavigationTab(
            tab, animated, activeSection, select, expand, modifier,
            transitioning = transitioningSection == tab,
            index = index,
            glyph = glyph
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.navActivation(
    tab: Screen,
    interaction: MutableInteractionSource,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit
): Modifier = if (tab == Screen.Account) {
    // A single action: don't wait for an identical double tap before opening sign-in.
    clickable(
        interactionSource = interaction,
        indication = ripple(),
        role = Role.Tab,
        onClick = { select(tab) }
    )
} else {
    combinedClickable(
        interactionSource = interaction,
        indication = ripple(),
        role = Role.Tab,
        onClick = { select(tab) },
        onDoubleClick = { expand(tab) },
        onLongClick = { expand(tab) },
        onLongClickLabel = stringResource(R.string.ui_expand)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StudioNavigationTab(
    tab: Screen,
    animated: Float,
    activeSection: Screen,
    select: (Screen) -> Unit,
    expand: (Screen) -> Unit,
    modifier: Modifier,
    transitioning: Boolean,
    index: Int,
    glyph: @Composable () -> Unit
) {
    val palette = MaterialTheme.colorScheme
    val weight = (1f - abs(animated - index)).coerceIn(0f, 1f)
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
            .navActivation(tab, interaction, select, expand)
            .testTag("nav-" + tab.name)
            .semantics { selected = activeSection == tab }
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(NavigationIconSlot).then(transitionMark).graphicsLayer {
                scaleX = (1f + NAVIGATION_SCALE_GAIN * weight) * feedback
                scaleY = scaleX
                translationY = -(0.5.dp.toPx() * weight)
            },
            contentAlignment = Alignment.Center
        ) {
            CompositionLocalProvider(LocalContentColor provides color, content = glyph)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(tab.navLabelRes),
            style = MaterialTheme.typography.labelMedium,
            color = color,
            fontWeight = if (activeSection == tab) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
