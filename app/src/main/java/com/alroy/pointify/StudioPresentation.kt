package com.alroy.pointify

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.Appearance

/** Responsive presentation shell; it does not own editor or navigation transitions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioScaffold(
    page: Screen,
    appearance: Appearance,
    scrollProgress: Float,
    visibleSection: Screen,
    requestedSection: Screen? = null,
    transitioningSection: Screen?,
    previewSeconds: Int,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onSelect: (Screen) -> Unit,
    onExpand: (Screen) -> Unit,
    accountAvatar: (@Composable () -> Unit)? = null,
    accountContent: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues, Boolean, Boolean) -> Unit
) {
    val progress = studioIndicatorTarget(
        page,
        scrollProgress,
        requestedSection,
        includeAccount = accountAvatar != null
    )
    val selected = if (page == Screen.Home) visibleSection else page
    val homeTab = selected.takeIf { page == Screen.Home && requestedSection == null }
    val bottomProgress = bottomIndicatorTarget(homeTab, accountAvatar != null, progress)
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= StudioDimensions.WideLayoutBreakpoint
        val rail = wide && !appearance.bottomNavigation
        Row(Modifier.fillMaxSize()) {
            val transition = transitioningSection.takeIf { page == Screen.Home }
            if (rail) {
                StudioRail(
                    progress,
                    selected,
                    select = onSelect,
                    expand = onExpand,
                    transitioningSection = transition,
                    accountAvatar = accountAvatar
                )
            }
            Scaffold(
                modifier = Modifier.weight(1f),
                snackbarHost = { StudioSnackbar(previewSeconds, snackbar) },
                topBar = {
                    StudioTopBar(page) {
                        // Community can handle an inner Back before Studio leaves the tab.
                        if (page in listOf(Screen.Community, Screen.Account) &&
                            backDispatcher != null
                        ) {
                            backDispatcher.onBackPressed()
                        } else {
                            onBack()
                        }
                    }
                },
                bottomBar = {
                    if (!rail) {
                        StudioBottomBar(
                            bottomProgress,
                            selected,
                            select = onSelect,
                            expand = onExpand,
                            transitioningSection = transition,
                            accountAvatar = accountAvatar
                        )
                    }
                }
            ) { inset ->
                StudioScaffoldBody(inset, accountContent) {
                    content(inset, wide, appearance.compact)
                }
            }
        }
    }
}

@Composable
private fun StudioScaffoldBody(
    inset: PaddingValues,
    accountContent: (@Composable () -> Unit)?,
    content: @Composable () -> Unit
) {
    val focus = LocalFocusManager.current
    LaunchedEffect(accountContent != null) {
        if (accountContent != null) focus.clearFocus()
    }
    Box(Modifier.fillMaxSize()) {
        val hidden = if (accountContent == null) {
            Modifier
        } else {
            Modifier.alpha(0f).clearAndSetSemantics { }
        }
        Box(hidden) { StudioBackgroundCommunityContent(accountContent == null, content) }
        if (accountContent != null) {
            Surface(Modifier.fillMaxSize().padding(inset)) { accountContent() }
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
            if (page != Screen.Home) {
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
    problem: StudioPointerMessage?,
    home: @Composable () -> Unit,
    library: @Composable () -> Unit,
    editor: @Composable ((DetailAnchor) -> Modifier) -> Unit,
    settings: @Composable ((DetailAnchor) -> Modifier) -> Unit,
    community: @Composable () -> Unit
) {
    val page = navigation.page
    if (page == Screen.Home || page == Screen.Community) {
        // Keep Community visible while Home measures and jumps to the selected anchor.
        Box(modifier) {
            if (page == Screen.Home) {
                val hiddenHome = if (navigation.scroll.isPositioningHomeSection) {
                    Modifier.testTag("studio-home-positioning")
                        .clearAndSetSemantics { }
                        .drawWithContent { }
                } else {
                    Modifier
                }
                StudioHomeViewport(hiddenHome, navigation, wide, compact, home)
            }
            if (navigation.presentationPage == Screen.Community) community()
        }
    } else {
        key(page) {
            StudioDetailLayout(
                modifier = modifier,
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
                    Screen.Home, Screen.Community, Screen.Account -> Unit
                    Screen.Library -> library()
                    Screen.Editor -> editor(anchor)
                    Screen.Settings -> settings(anchor)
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
    }
}

@Composable
internal fun StudioProblemBanner(problem: StudioPointerMessage?) {
    if (problem == null) return
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.testTag(
            if (problem.failure) "studio-pointer-error" else "studio-pointer-availability"
        ),
        shape = panelShape,
        color = if (problem.failure) colors.errorContainer else colors.surfaceContainerHigh,
        contentColor = if (problem.failure) colors.onErrorContainer else colors.onSurfaceVariant
    ) {
        Column(Modifier.fillMaxWidth().padding(StudioDimensions.PanelPadding)) {
            Text(problem.text)
            if (problem.enablerGuide) {
                EnablerGuideButton()
            }
        }
    }
}

private const val ENABLER_GUIDE_URL =
    "https://github.com/alroy214/Pointify/blob/main/enabler/README.md"

@Composable
private fun EnablerGuideButton() {
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val error = stringResource(R.string.open_system_pointer_enabler_guide_failed)
    TextButton(
        onClick = {
            try {
                uri.openUri(ENABLER_GUIDE_URL)
            } catch (_: IllegalArgumentException) {
                android.widget.Toast.makeText(
                    context,
                    error,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        },
        modifier = Modifier.testTag("open-enabler-guide")
    ) {
        Text(stringResource(R.string.open_system_pointer_enabler_guide))
    }
}

internal data class StudioPointerMessage(
    val text: String,
    val failure: Boolean,
    val enablerGuide: Boolean = false
)
