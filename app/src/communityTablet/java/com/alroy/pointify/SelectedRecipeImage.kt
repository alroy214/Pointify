package com.alroy.pointify

import android.content.Context
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.widget.ImageView

/** A selected preview owns playback only while attached, visible and in the focused window. */
internal class SelectedRecipeImage(context: Context) : ImageView(context) {
    init {
        scaleType = ScaleType.FIT_CENTER
    }

    fun showPreview(next: Drawable) {
        if (drawable !== next) {
            setRecipeMotion(drawable as? Animatable, enabled = false)
            setImageDrawable(next)
        }
        updateMotion()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateMotion()
    }

    override fun onDetachedFromWindow() {
        setRecipeMotion(drawable as? Animatable, enabled = false)
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        updateMotion()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateMotion(visible = isVisible)
    }

    private fun updateMotion(visible: Boolean = isShown) {
        setRecipeMotion(drawable as? Animatable, isAttachedToWindow && hasWindowFocus() && visible)
    }
}

internal fun setRecipeMotion(animation: Animatable?, enabled: Boolean) {
    when {
        animation == null || animation.isRunning == enabled -> Unit
        enabled -> animation.start()
        else -> animation.stop()
    }
}
