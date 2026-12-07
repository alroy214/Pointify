package com.alroy.pointify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import com.alroy.pointify.core.Shape as PointerShape

private val PREVIEW_LIGHT_BG = Color(0xfff3f4f6)
private val PREVIEW_DARK_BG = Color(0xff202124)
private val PREVIEW_LIGHT_GRID = Color(0xffe0e2e5)
private val PREVIEW_DARK_GRID = Color(0xff333438)
private val PREVIEW_LIGHT_LABEL = Color(0xff546175)
private val PREVIEW_DARK_LABEL = Color(0xffc0c9da)
private val HOTSPOT_MARKER = Color(0xffd23b57)

@Composable internal fun StudioSection(
    title: String,
    subtitle: String,
    open: () -> Unit,
    reset: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        shape = panelShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.padding(StudioDimensions.PanelPadding),
            verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
        ) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = open),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (reset != null) ResetButton(title, reset)
                ExpandButton(title, open)
            }
            MiniDivider()
            content()
        }
    }
}

@Composable internal fun MiniDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
}

@Composable
internal fun SectionLink(title: String, subtitle: String, onClick: () -> Unit, icon: StudioGlyph) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = StudioDimensions.MinTouchTarget)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val glyphColor = if (icon == StudioGlyph.ShieldAlert) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
        CompositionLocalProvider(LocalContentColor provides glyphColor) { ActionGlyph(icon) }
        Spacer(Modifier.width(StudioDimensions.ContentGap))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_chevron_end),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp)
        )
    }
}

@Composable internal fun PointerGrid(
    entries: List<SavedPointer>,
    columns: Int,
    images: LocalImages,
    favorites: Set<String>,
    choose: (SavedPointer) -> Unit,
    favorite: (SavedPointer) -> Unit,
    markEnd: Boolean = false,
    actions: DesignActions? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)) {
        val rows = entries.chunked(columns)
        rows.forEachIndexed { index, row ->
            val isEnd = index == rows.lastIndex && markEnd
            Row(
                modifier = if (isEnd) {
                    Modifier.fillMaxWidth().testTag(
                        "studio-detail-end"
                    )
                } else {
                    Modifier
                },
                horizontalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap),
                verticalAlignment = Alignment.Top
            ) {
                row.forEach { p ->
                    key(p.id) {
                        PointerTile(
                            p,
                            images,
                            p.id in favorites,
                            {
                                choose(p)
                            },
                            { favorite(p) },
                            Modifier.weight(1f),
                            actions?.takeIf {
                                p.id in
                                    it.ids
                            }
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExpandButton(section: String, open: () -> Unit) {
    val expandDescription = stringResource(R.string.a11y_expand_section, section)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = {
            PlainTooltip { Text(stringResource(R.string.ui_expand)) }
        },
        state = rememberTooltipState()
    ) {
        IconButton(
            onClick = open,
            modifier = Modifier.semantics {
                contentDescription = expandDescription
            }
        ) {
            StudioVectorIcon(R.drawable.ic_action_expand, StudioDimensions.NavigationIcon)
        }
    }
}

@Composable
internal fun ConfirmDefaultsDialog(section: String, dismiss: () -> Unit, reset: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.ui_restore_defaults)) },
        text = { Text(stringResource(R.string.dialog_reset_section_body, section)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                reset()
            }) { Text(stringResource(R.string.ui_restore_defaults_f21743c4)) }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResetButton(section: String, reset: () -> Unit) {
    val resetDescription = stringResource(R.string.a11y_reset_section, section)
    var confirm by remember { mutableStateOf(false) }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = {
            PlainTooltip { Text(stringResource(R.string.ui_restore_defaults_f21743c4)) }
        },
        state = rememberTooltipState()
    ) {
        IconButton(
            onClick = { confirm = true },
            modifier = Modifier.semantics { contentDescription = resetDescription }
        ) {
            StudioVectorIcon(R.drawable.ic_action_reset_filled, StudioDimensions.ActionIcon)
        }
    }
    if (confirm) ConfirmDefaultsDialog(section, { confirm = false }, reset)
}

@Composable internal fun SectionTitle(eyebrow: String, title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            eyebrow,
            color = MaterialTheme.colorScheme.primary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp
        )
        Text(
            title,
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-1).sp
        )
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable internal fun Panel(
    title: String,
    reset: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        shape = panelShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.padding(StudioDimensions.LargePanelPadding),
            verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
        ) {
            if (reset ==
                null
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    ResetButton(title, reset)
                }
            }
            content()
        }
    }
}

@Composable internal fun FeaturePanel(title: String, subtitle: String, body: String) {
    Panel(title) {
        Text(subtitle, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Hero(
    d: PointerDesign,
    images: LocalImages,
    wide: Boolean,
    labelTag: String? = null
) {
    Card(
        shape = panelShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.ui_preview),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(PREVIEW_LIGHT_BG, PREVIEW_DARK_BG).forEachIndexed { i, bg ->
                    Box(
                        Modifier.weight(
                            1f
                        ).height(
                            if (wide) 232.dp else 170.dp
                        ).clip(RoundedCornerShape(20.dp)).background(bg),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(Modifier.matchParentSize()) {
                            val step = 24.dp.toPx()
                            var x =
                                step / 2
                            while (x <
                                size.width
                            ) {
                                var y =
                                    step / 2
                                while (y <
                                    size.height
                                ) {
                                    drawCircle(
                                        if (i ==
                                            0
                                        ) {
                                            PREVIEW_LIGHT_GRID
                                        } else {
                                            PREVIEW_DARK_GRID
                                        },
                                        radius = .8.dp.toPx(),
                                        center = Offset(x, y)
                                    )
                                    y +=
                                        step
                                }
                                x += step
                            }
                        }
                        PointerPreview(d, images, Modifier.size(if (wide)128.dp else 104.dp))
                        Text(
                            if (i ==
                                0
                            ) {
                                stringResource(R.string.ui_light)
                            } else {
                                stringResource(R.string.ui_dark)
                            },
                            Modifier.align(Alignment.BottomStart).padding(12.dp),
                            color = if (i ==
                                0
                            ) {
                                PREVIEW_LIGHT_LABEL
                            } else {
                                PREVIEW_DARK_LABEL
                            },
                            fontSize = 10.sp,
                            letterSpacing = 1.sp
                        )
                    }
                }
            }
            Text(
                if (d.imageId ==
                    null
                ) {
                    stringResource(
                        R.string.ui_pointer_size_summary,
                        d.shape.displayLabel(),
                        d.sizeDp.roundToInt()
                    )
                } else {
                    stringResource(
                        R.string.ui_imported_size_summary,
                        d.sizeDp.roundToInt()
                    )
                },
                Modifier.padding(horizontal = 6.dp).then(
                    if (labelTag !=
                        null
                    ) {
                        Modifier.testTag(labelTag)
                    } else {
                        Modifier
                    }
                ),
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
internal fun PointerPreview(d: PointerDesign, images: LocalImages, modifier: Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, d, images) {
        value = withContext(Dispatchers.IO) {
            var source: android.graphics.Bitmap? = null
            try {
                source = images.get(d.imageId)
                PointerRenderer.render(
                    d,
                    PointerLimits.PREVIEW_DENSITY,
                    source
                ).bitmap.asImageBitmap()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("Pointify", "Pointer preview rendering failed", error)
                null
            } finally {
                source?.recycle()
            }
        }
    }
    val preview = bitmap
    if (preview != null) {
        Image(preview, stringResource(R.string.a11y_pointer_preview), modifier)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.ui_image_missing),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable private fun PointerTile(
    p: SavedPointer,
    images: LocalImages,
    fav: Boolean,
    onChoose: () -> Unit,
    onFavorite: () -> Unit,
    modifier: Modifier,
    actions: DesignActions? = null
) {
    val displayName = p.displayName()
    val chooseDescription = stringResource(R.string.a11y_choose_design, displayName)
    val actionsDescription = stringResource(R.string.a11y_design_actions, displayName)
    val favoriteDescription = if (fav) {
        stringResource(
            R.string.a11y_remove_favorite,
            displayName
        )
    } else {
        stringResource(R.string.a11y_add_favorite, displayName)
    }
    var menuOpen by remember { mutableStateOf(false) }
    OutlinedCard(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier.fillMaxWidth().height(
                    108.dp
                ).clip(
                    RoundedCornerShape(16.dp)
                ).background(MaterialTheme.colorScheme.surfaceContainerLowest)
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clickable(role = Role.Button, onClick = onChoose).semantics {
                        contentDescription =
                            chooseDescription
                    },
                    contentAlignment = Alignment.Center
                ) {
                    PointerPreview(p.design, images, Modifier.size(66.dp))
                }
                if (actions != null) {
                    Box(Modifier.align(Alignment.TopEnd).padding(2.dp)) {
                        FilledTonalIconButton(
                            onClick = { menuOpen = true },
                            enabled = actions.enabled,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier.semantics {
                                contentDescription = actionsDescription
                            }
                        ) {
                            StudioVectorIcon(
                                R.drawable.ic_action_overflow,
                                StudioDimensions.NavigationIcon
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = {
                                Text(stringResource(R.string.ui_export))
                            }, leadingIcon = { ActionGlyph(StudioGlyph.Export) }, onClick = {
                                menuOpen =
                                    false
                                actions.export(p)
                            })
                            DropdownMenuItem(text = {
                                Text(stringResource(R.string.ui_share))
                            }, leadingIcon = { ActionGlyph(StudioGlyph.Share) }, onClick = {
                                menuOpen =
                                    false
                                actions.share(p)
                            })
                            MiniDivider()
                            DropdownMenuItem(text = {
                                Text(
                                    stringResource(R.string.ui_remove),
                                    color = MaterialTheme.colorScheme.error
                                )
                            }, leadingIcon = {
                                CompositionLocalProvider(
                                    LocalContentColor provides MaterialTheme.colorScheme.error
                                ) {
                                    ActionGlyph(StudioGlyph.Remove)
                                }
                            }, onClick = {
                                menuOpen =
                                    false
                                actions.remove(p)
                            })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    displayName,
                    Modifier.weight(1f).clickable(role = Role.Button, onClick = onChoose),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1
                )
                IconButton(
                    onClick = onFavorite,
                    modifier = Modifier.semantics {
                        contentDescription =
                            favoriteDescription
                    }
                ) {
                    Text(
                        if (fav)"♥" else "♡",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 24.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorControls(
    d: PointerDesign,
    onEdit: (PointerDesign) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Panel(stringResource(R.string.ui_shape), reset = {
            onEdit(d.withShape(StudioState().draft.shape))
        }) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PointerShape.entries.forEach { s ->
                    FilterChip(
                        selected =
                        d.imageId == null && d.shape == s,
                        onClick = {
                            onEdit(d.withShape(s))
                        },
                        label = { Text(s.displayLabel()) }
                    )
                }
            }
        }
        if (d.imageId ==
            null
        ) {
            Panel(stringResource(R.string.ui_color_outline), reset = {
                val default = StudioState().draft
                onEdit(
                    d.copy(
                        fill = default.fill,
                        outline = default.outline,
                        strokeDp = default.strokeDp
                    )
                )
            }) {
                ColorPicker(stringResource(R.string.ui_fill), d.fill) { onEdit(d.copy(fill = it)) }
                ColorPicker(stringResource(R.string.ui_outline), d.outline) {
                    onEdit(d.copy(outline = it))
                }
                ValueSlider(
                    stringResource(R.string.ui_outline_width),
                    d.strokeDp,
                    PointerLimits.STROKE,
                    SliderValueFormat.OutlineDp
                ) {
                    onEdit(d.copy(strokeDp = it))
                }
            }
        }
        Panel(stringResource(R.string.ui_size_visibility), reset = {
            onEdit(
                d.copy(sizeDp = PointerLimits.DEFAULT_SIZE_DP, opacity = PointerLimits.MAX_OPACITY)
            )
        }) {
            ValueSlider(
                stringResource(R.string.ui_size),
                d.sizeDp,
                PointerLimits.SIZE,
                SliderValueFormat.SizeDp
            ) {
                onEdit(d.copy(sizeDp = it))
            }
            ValueSlider(
                stringResource(R.string.ui_transparency),
                (1f - d.opacity) * PointerLimits.PERCENT,
                PointerLimits.TRANSPARENCY_PERCENT,
                SliderValueFormat.Percent
            ) {
                onEdit(
                    d.copy(
                        opacity =
                        1f - it / PointerLimits.PERCENT
                    )
                )
            }
        }
    }
}
internal enum class SliderValueFormat { SizeDp, OutlineDp, Percent }

@Composable
internal fun ValueSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: SliderValueFormat,
    physicalCoordinates: Boolean = false,
    change: (Float) -> Unit
) {
    val display = when (format) {
        SliderValueFormat.SizeDp -> stringResource(R.string.value_size_dp, value.roundToInt())
        SliderValueFormat.OutlineDp -> stringResource(
            R.string.value_outline_dp,
            (value * 10).roundToInt() / 10f
        )
        SliderValueFormat.Percent -> stringResource(R.string.value_percent, value.roundToInt())
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Text(display, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    }
    // Only the physical axis is fixed LTR; labels and surrounding layout follow the locale.
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides
            if (physicalCoordinates) {
                androidx.compose.ui.unit.LayoutDirection.Ltr
            } else {
                layoutDirection
            }
    ) {
        Slider(
            value = value,
            onValueChange = change,
            valueRange = range,
            modifier = Modifier.semantics { contentDescription = label }
        )
    }
}

@Composable internal fun ColorPicker(label: String, value: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier.size(
                28.dp
            ).clip(
                CircleShape
            ).background(Color(value)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
        )
        Spacer(Modifier.width(StudioDimensions.ContentGap))
        Text(label, Modifier.weight(1f))
        Text("#" + String.format("%06X", value and PointerLimits.RGB_MASK))
    }
    if (open) {
        ColorDialog(label, value, { open = false }, {
            onChange(it)
            open = false
        })
    }
}

@Composable internal fun Precision(
    d: PointerDesign,
    images: LocalImages,
    onEdit: (PointerDesign) -> Unit,
    modifier: Modifier = Modifier
) {
    Panel(stringResource(R.string.ui_click_point), reset = {
        onEdit(d.resetHotspot())
    }, modifier = modifier) {
        Text(
            stringResource(R.string.ui_move_the_target_to_the_exact_click_location),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            Modifier.size(
                150.dp
            ).align(
                Alignment.CenterHorizontally
            ).clip(
                RoundedCornerShape(18.dp)
            ).background(MaterialTheme.colorScheme.surfaceContainerLowest),
            contentAlignment = Alignment.Center
        ) {
            PointerPreview(d, images, Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                val p = Offset(size.width * d.hotspotX, size.height * d.hotspotY)
                drawCircle(Color.White, 7.dp.toPx(), p)
                drawCircle(HOTSPOT_MARKER, 4.dp.toPx(), p)
            }
        }
        ValueSlider(
            stringResource(R.string.ui_horizontal),
            d.hotspotX * PointerLimits.PERCENT,
            PointerLimits.HOTSPOT_PERCENT,
            SliderValueFormat.Percent,
            physicalCoordinates = true
        ) {
            onEdit(
                d.copy(
                    hotspotX =
                    it / PointerLimits.PERCENT
                )
            )
        }
        ValueSlider(
            stringResource(R.string.ui_vertical),
            d.hotspotY * PointerLimits.PERCENT,
            PointerLimits.HOTSPOT_PERCENT,
            SliderValueFormat.Percent
        ) {
            onEdit(
                d.copy(
                    hotspotY =
                    it / PointerLimits.PERCENT
                )
            )
        }
    }
}

@Composable
internal fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = StudioDimensions.MinTouchTarget)
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(StudioDimensions.ContentGap))
        // The parent owns the single toggle action and accessibility state.
        Switch(checked = checked, onCheckedChange = null)
    }
}
