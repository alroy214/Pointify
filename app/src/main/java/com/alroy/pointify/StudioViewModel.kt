package com.alroy.pointify

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.engine.SamsungEngine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Activity-retained dependencies and persisted studio state.
 *
 * Deliberately does not own a native preview job, Activity reference, launcher
 * or display listener: those must remain bound to the visible composition.
 * The editor owns a separate bounded saveable session; this ViewModel owns
 * persisted data and application-scoped dependencies.
 */
internal class StudioViewModel(application: Application) : AndroidViewModel(application) {
    val store = StudioStore(application)
    val images = LocalImages(application)
    val engine = SamsungEngine()

    val state: StateFlow<StudioState?> =
        store.states.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun addColor(color: Int) {
        viewModelScope.launch {
            store.change { current ->
                current.copy(
                    customColors = (
                        listOf(
                            color
                        ) + current.customColors
                        ).distinct().take(PointerLimits.MAX_PERSONAL_COLORS)
                )
            }
        }
    }

    fun removeColor(color: Int) {
        viewModelScope.launch {
            store.change { current ->
                current.copy(customColors = current.customColors.filterNot { it == color })
            }
        }
    }
}
