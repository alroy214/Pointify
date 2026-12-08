package com.alroy.pointify

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.Appearance

private const val PAGE_ENTRANCE_DURATION_MS = 180
private const val PAGE_START_ALPHA = .88f
private val NavigationRailTabHeight = 72.dp
private val NavigationRailTrackInset = 12.dp

/** Responsive presentation shell; it does not own editor or navigation transitions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioScaffold(
    page: Screen,
    appearance: Appearance,
    scrollProgress: Float,
    visibleSection: Screen,
    previewSeconds: Int,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onSelect: (Screen) -> Unit,
    onExpand: (Screen) -> Unit,
    content: @Composable (PaddingValues, Boolean, Boolean) -> Unit
) {
    val progress = if (page == Screen.Home) {
        scrollProgress
    } else {
        navigationScreens.indexOf(page).toFloat()
    }
    val selected = if (page == Screen.Home) visibleSection else page
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= StudioDimensions.WideLayoutBreakpoint
        val safeInsets = WindowInsets.safeDrawing.asPaddingValues()
        val railHeight =
            NavigationRailTabHeight * navigationScreens.size + NavigationRailTrackInset +
                safeInsets.calculateTopPadding() + safeInsets.calculateBottomPadding()
        val rail = wide && !appearance.bottomNavigation && maxHeight >= railHeight
        Row(Modifier.fillMaxSize()) {
            if (rail) StudioRail(progress, selected, select = onSelect, expand = onExpand)
            Scaffold(
                modifier = Modifier.weight(1f),
                snackbarHost = { StudioSnackbar(previewSeconds, snackbar) },
                topBar = { StudioTopBar(page, onBack) },
                bottomBar = {
                    if (!rail) {
                        StudioBottomBar(
                            progress,
                            selected,
                            select = onSelect,
                            expand = onExpand
                        )
                    }
                }
            ) { inset ->
                content(inset, wide, appearance.compact)
            }
        }
    }
}

@Composable
private fun StudioSnackbar(previewSeconds: Int, snackbar: SnackbarHostState) {
    if (previewSeconds > 0) {
        Snackbar(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                stringResource(
                    R.string.pointer_preview_explanation
                )
            )
        }
    } else {
        SnackbarHost(snackbar)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudioTopBar(page: Screen, onBack: () -> Unit) {
    val backDescription = stringResource(R.string.a11y_back)
    CenterAlignedTopAppBar(
        title = {
            Text(
                stringResource(if (page == Screen.Home) R.string.app_name else page.titleRes),
                fontWeight = FontWeight.SemiBold
            )
        },
        navigationIcon = {
            if (page != Screen.Home && page != Screen.Community) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("studio-back").semantics {
                        contentDescription = backDescription
                    }
                ) {
                    StudioVectorIcon(R.drawable.ic_action_back, StudioDimensions.NavigationIcon)
                }
            }
        }
    )
}

/** Routes presentation slots without owning their data or action implementations. */
@Composable
internal fun StudioScreenRouter(
    modifier: Modifier,
    navigation: StudioNavigationState,
    wide: Boolean,
    compact: Boolean,
    problem: String?,
    home: @Composable () -> Unit,
    library: @Composable () -> Unit,
    editor: @Composable ((DetailAnchor) -> Modifier) -> Unit,
    settings: @Composable ((DetailAnchor) -> Modifier) -> Unit,
    community: @Composable () -> Unit
) {
    val page = navigation.page
    val entrance = remember(page) { Animatable(PAGE_START_ALPHA) }
    LaunchedEffect(page) { entrance.animateTo(1f, tween(PAGE_ENTRANCE_DURATION_MS)) }
    val animatedModifier = modifier.graphicsLayer { alpha = entrance.value }
    if (page == Screen.Home) {
        StudioHomeViewport(animatedModifier, navigation, wide, compact, home)
    } else if (page == Screen.Community) {
        Box(animatedModifier) { community() }
    } else {
        key(page) {
            StudioDetailLayout(
                modifier = animatedModifier,
                scroll = navigation.scroll.detailScroll(page),
                requestedAnchor = navigation.scroll.pendingDetail,
                onAnchorReached = navigation.scroll::completeDetailAnchor,
                wide = wide,
                compact = compact
            ) { anchor ->
                if (page == Screen.Editor || page == Screen.Settings) {
                    StudioProblemBanner(problem)
                }
                when (page) {
                    Screen.Home -> Unit
                    Screen.Library -> library()
                    Screen.Editor -> editor(anchor)
                    Screen.Settings -> settings(anchor)
                    Screen.Community -> Unit
                }
            }
        }
    }
}

@Composable
private fun StudioHomeViewport(
    modifier: Modifier,
    navigation: StudioNavigationState,
    wide: Boolean,
    compact: Boolean,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(modifier) {
        val horizontal = if (wide && !compact) 32.dp else 16.dp
        val vertical = if (compact) 10.dp else 18.dp
        val spacing = if (compact) 12.dp else 20.dp
        StudioStageLayout(
            constraints.maxHeight,
            navigation.scroll.homeScroll,
            horizontal,
            vertical,
            spacing,
            navigation.scroll::updateGeometry,
            content
        )
        if (navigation.scroll.homeScroll.value > 0) {
            // Soften the cut edge of the scrolled content, without changing its geometry.
            val surface = MaterialTheme.colorScheme.surface
            Box(
                Modifier.fillMaxWidth().height(10.dp).background(
                    Brush.verticalGradient(listOf(surface, surface.copy(alpha = 0f)))
                )
            )
        }
    }
}

@Composable
private fun StudioProblemBanner(problem: String?) {
    if (problem == null) return
    Surface(shape = panelShape, color = MaterialTheme.colorScheme.errorContainer) {
        Text(
            problem,
            Modifier.fillMaxWidth().padding(16.dp),
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
