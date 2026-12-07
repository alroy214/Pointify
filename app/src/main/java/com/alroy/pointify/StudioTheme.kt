package com.alroy.pointify

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

private object DarkPalette {
    val primary = Color(0xffc8bfff)
    val onPrimary = Color(0xff2d2158)
    val primaryContainer = Color(0xff49377d)
    val onPrimaryContainer = Color(0xffe8deff)
    val secondary = Color(0xff9ee6d7)
    val onSecondary = Color(0xff123b36)
    val secondaryContainer = Color(0xff25534b)
    val onSecondaryContainer = Color(0xffc3f3e9)
    val background = Color(0xff16141c)
    val surface = Color(0xff16141c)
    val onSurface = Color(0xffe3e2e7)
    val onBackground = Color(0xffe3e2e7)
    val surfaceContainerLowest = Color(0xff100e15)
    val surfaceContainerLow = Color(0xff211e2a)
    val surfaceContainer = Color(0xff272332)
    val surfaceContainerHigh = Color(0xff312c3c)
    val surfaceContainerHighest = Color(0xff3d364a)
    val surfaceTint = Color(0xffc8bfff)
}

internal fun pointifyDarkScheme() = darkColorScheme(
    primary = DarkPalette.primary,
    onPrimary = DarkPalette.onPrimary,
    primaryContainer = DarkPalette.primaryContainer,
    onPrimaryContainer = DarkPalette.onPrimaryContainer,
    secondary = DarkPalette.secondary,
    onSecondary = DarkPalette.onSecondary,
    secondaryContainer = DarkPalette.secondaryContainer,
    onSecondaryContainer = DarkPalette.onSecondaryContainer,
    background = DarkPalette.background,
    surface = DarkPalette.surface,
    onSurface = DarkPalette.onSurface,
    onBackground = DarkPalette.onBackground,
    surfaceContainerLowest = DarkPalette.surfaceContainerLowest,
    surfaceContainerLow = DarkPalette.surfaceContainerLow,
    surfaceContainer = DarkPalette.surfaceContainer,
    surfaceContainerHigh = DarkPalette.surfaceContainerHigh,
    surfaceContainerHighest = DarkPalette.surfaceContainerHighest,
    surfaceTint = DarkPalette.surfaceTint
)

private object LightPalette {
    val primary = Color(0xff6446b5)
    val primaryContainer = Color(0xffe8deff)
    val onPrimaryContainer = Color(0xff291650)
    val secondary = Color(0xff196b60)
    val secondaryContainer = Color(0xffc3f3e9)
    val onSecondaryContainer = Color(0xff073b35)
    val background = Color(0xfffaf7ff)
    val surface = Color(0xfffaf7ff)
    val onSurface = Color(0xff211b2b)
    val onBackground = Color(0xff211b2b)
    val surfaceContainerLow = Color(0xfff2ecfa)
    val surfaceContainer = Color(0xffeae2f5)
    val surfaceContainerHigh = Color(0xffe1d7ee)
    val surfaceContainerHighest = Color(0xffd9cce8)
    val surfaceTint = Color(0xff6446b5)
}

internal fun pointifyLightScheme() = lightColorScheme(
    primary = LightPalette.primary,
    onPrimary = Color.White,
    primaryContainer = LightPalette.primaryContainer,
    onPrimaryContainer = LightPalette.onPrimaryContainer,
    secondary = LightPalette.secondary,
    onSecondary = Color.White,
    secondaryContainer = LightPalette.secondaryContainer,
    onSecondaryContainer = LightPalette.onSecondaryContainer,
    background = LightPalette.background,
    surface = LightPalette.surface,
    onSurface = LightPalette.onSurface,
    onBackground = LightPalette.onBackground,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = LightPalette.surfaceContainerLow,
    surfaceContainer = LightPalette.surfaceContainer,
    surfaceContainerHigh = LightPalette.surfaceContainerHigh,
    surfaceContainerHighest = LightPalette.surfaceContainerHighest,
    surfaceTint = LightPalette.surfaceTint
)
