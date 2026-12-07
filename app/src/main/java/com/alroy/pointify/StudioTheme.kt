package com.alroy.pointify

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

internal fun pointifyDarkScheme() = darkColorScheme(
        primary = Color(0xffc8bfff),
        onPrimary = Color(0xff2d2158),
        primaryContainer = Color(0xff49377d),
        onPrimaryContainer = Color(0xffe8deff),
        secondary = Color(0xff9ee6d7),
        onSecondary = Color(0xff123b36),
        secondaryContainer = Color(0xff25534b),
        onSecondaryContainer = Color(0xffc3f3e9),
        background = Color(0xff16141c),
        surface = Color(0xff16141c),
        onSurface = Color(0xffe3e2e7),
        onBackground = Color(0xffe3e2e7),
        surfaceContainerLowest = Color(0xff100e15),
        surfaceContainerLow = Color(0xff211e2a),
        surfaceContainer = Color(0xff272332),
        surfaceContainerHigh = Color(0xff312c3c),
        surfaceContainerHighest = Color(0xff3d364a),
    surfaceTint = Color(0xffc8bfff)
    )

internal fun pointifyLightScheme() = lightColorScheme(
        primary = Color(0xff6446b5),
        onPrimary = Color.White,
        primaryContainer = Color(0xffe8deff),
        onPrimaryContainer = Color(0xff291650),
        secondary = Color(0xff196b60),
        onSecondary = Color.White,
        secondaryContainer = Color(0xffc3f3e9),
        onSecondaryContainer = Color(0xff073b35),
        background = Color(0xfffaf7ff),
        surface = Color(0xfffaf7ff),
        onSurface = Color(0xff211b2b),
        onBackground = Color(0xff211b2b),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xfff2ecfa),
        surfaceContainer = Color(0xffeae2f5),
        surfaceContainerHigh = Color(0xffe1d7ee),
        surfaceContainerHighest = Color(0xffd9cce8),
    surfaceTint = Color(0xff6446b5)
    )
