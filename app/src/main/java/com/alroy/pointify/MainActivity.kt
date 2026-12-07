package com.alroy.pointify

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.ThemeMode

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = ViewModelProvider(this)[StudioViewModel::class.java]
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val dark = when (state?.theme) {
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
                else -> isSystemInDarkTheme()
            }
            val wallpaperActive =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && state?.dynamic == true
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                state?.dynamic == true
            ) {
                if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            } else if (dark) {
                darkColorScheme(
                    primary = Color(
                        0xffc8bfff
                    ),
                    onPrimary = Color(
                        0xff2d2158
                    ),
                    primaryContainer = Color(
                        0xff49377d
                    ),
                    onPrimaryContainer = Color(
                        0xffe8deff
                    ),
                    secondary = Color(
                        0xff9ee6d7
                    ),
                    onSecondary = Color(
                        0xff123b36
                    ),
                    secondaryContainer = Color(
                        0xff25534b
                    ),
                    onSecondaryContainer = Color(
                        0xffc3f3e9
                    ),
                    background = Color(
                        0xff16141c
                    ),
                    surface = Color(
                        0xff16141c
                    ),
                    onSurface = Color(
                        0xffe3e2e7
                    ),
                    onBackground = Color(
                        0xffe3e2e7
                    ),
                    surfaceContainerLowest = Color(
                        0xff100e15
                    ),
                    surfaceContainerLow = Color(
                        0xff211e2a
                    ),
                    surfaceContainer = Color(
                        0xff272332
                    ),
                    surfaceContainerHigh = Color(
                        0xff312c3c
                    ),
                    surfaceContainerHighest = Color(0xff3d364a), surfaceTint = Color(0xffc8bfff)
                )
            } else {
                lightColorScheme(
                    primary = Color(
                        0xff6446b5
                    ),
                    onPrimary = Color.White,
                    primaryContainer = Color(
                        0xffe8deff
                    ),
                    onPrimaryContainer = Color(
                        0xff291650
                    ),
                    secondary = Color(
                        0xff196b60
                    ),
                    onSecondary = Color.White,
                    secondaryContainer = Color(
                        0xffc3f3e9
                    ),
                    onSecondaryContainer = Color(
                        0xff073b35
                    ),
                    background = Color(
                        0xfffaf7ff
                    ),
                    surface = Color(
                        0xfffaf7ff
                    ),
                    onSurface = Color(
                        0xff211b2b
                    ),
                    onBackground = Color(
                        0xff211b2b
                    ),
                    surfaceContainerLowest = Color.White,
                    surfaceContainerLow = Color(
                        0xfff2ecfa
                    ),
                    surfaceContainer = Color(
                        0xffeae2f5
                    ),
                    surfaceContainerHigh = Color(
                        0xffe1d7ee
                    ),
                    surfaceContainerHighest = Color(0xffd9cce8), surfaceTint = Color(0xff6446b5)
                )
            }
            val appearance = state?.appearance ?: Appearance()
            val density = LocalDensity.current
            val palette = PersonalPalette(
                colors = state?.customColors.orEmpty(),
                add = model::addColor,
                remove = model::removeColor
            )
            CompositionLocalProvider(
                LocalDensity provides
                    Density(
                        density.density * appearance.uiScale,
                        density.fontScale * appearance.textScale
                    ),
                LocalAppearance provides appearance,
                LocalPersonalPalette provides palette
            ) {
                MaterialTheme(
                    colorScheme = customizedColors(
                        scheme,
                        appearance,
                        wallpaperColors = wallpaperActive
                    )
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        state?.let { Studio(it, model.store, model.images, model.engine) }
                            ?: Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                    }
                }
            }
        }
    }
}
