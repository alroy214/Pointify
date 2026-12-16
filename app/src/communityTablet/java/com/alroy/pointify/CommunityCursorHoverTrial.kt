package com.alroy.pointify

import android.hardware.input.InputManager
import android.view.InputDevice
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.community.CommunityCursorTrial
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.core.PointerRenderer
import kotlinx.coroutines.delay

private const val TRIAL_DURATION_MS = 5_000L

/** Only the swatch's Android hover cursor changes; no system setter or saved state is touched. */
@Composable
internal fun rememberCommunityCursorTrial(
    design: GalleryDesign,
    mouseAvailable: Boolean = rememberMouseAvailable()
): CommunityCursorTrial? {
    val density = LocalDensity.current.density
    val native = remember(design.pointer, design.hasImage, design.expertMime) {
        if (design.hasImage || design.expertMime != null) {
            null
        } else {
            runCatching { design.pointer?.toNativePointer() }.getOrNull()
        }
    }
    if (!mouseAvailable || native == null) return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var icon by remember(design.id, native, density, lifecycle) {
        mutableStateOf<PointerIcon?>(null)
    }
    DisposableEffect(lifecycle, design.id, native, density) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) icon = null
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(icon) {
        if (icon != null) {
            delay(TRIAL_DURATION_MS)
            icon = null
        }
    }
    val active = icon
    return CommunityCursorTrial(
        hoverModifier = active?.let {
            Modifier.pointerHoverIcon(it, overrideDescendants = true)
                .testTag("community-cursor-hover-trial")
        } ?: Modifier,
        controls = {
            TrialControls(
                active = active != null,
                toggle = {
                    if (active != null) {
                        icon = null
                    } else if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        icon = runCatching {
                            PointerIcon(PointerRenderer.render(native, density, null).icon())
                        }.getOrNull()
                    }
                }
            )
        }
    )
}

@Composable
private fun TrialControls(active: Boolean, toggle: () -> Unit) {
    Column {
        OutlinedButton(onClick = toggle, modifier = Modifier.testTag("community-try-cursor")) {
            Text(
                stringResource(
                    if (active) {
                        R.string.community_cursor_trial_stop
                    } else {
                        R.string.community_cursor_trial_start
                    }
                )
            )
        }
        if (active) Text(stringResource(R.string.community_cursor_trial_move))
    }
}

@Composable
private fun rememberMouseAvailable(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(InputManager::class.java) }
    var available by remember(manager) { mutableStateOf(manager.hasMouse()) }
    DisposableEffect(manager) {
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                available = manager.hasMouse()
            }
            override fun onInputDeviceChanged(deviceId: Int) {
                available = manager.hasMouse()
            }
            override fun onInputDeviceRemoved(deviceId: Int) {
                available = manager.hasMouse()
            }
        }
        manager?.registerInputDeviceListener(listener, null)
        available = manager.hasMouse()
        onDispose { manager?.unregisterInputDeviceListener(listener) }
    }
    return available
}

private fun InputManager?.hasMouse(): Boolean {
    val manager = this ?: return false
    return manager.inputDeviceIds.any { id ->
        manager.getInputDevice(id)?.supportsSource(InputDevice.SOURCE_MOUSE) == true
    }
}
