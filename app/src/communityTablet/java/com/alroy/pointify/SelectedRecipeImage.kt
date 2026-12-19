package com.alroy.pointify

import android.content.Context
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView

/** Use the platform ImageView without a custom subclass or an AppCompat theme dependency. */
internal fun selectedRecipeImage(context: Context): ImageView = ImageView(context).apply {
    scaleType = ImageView.ScaleType.FIT_CENTER
    addOnAttachStateChangeListener(SelectedRecipePlayback(this))
}

internal fun ImageView.showRecipePreview(next: Drawable) {
    if (drawable !== next) {
        setRecipeMotion(drawable as? Animatable, enabled = false)
        setImageDrawable(next)
    }
    updateRecipeMotion()
}

private class SelectedRecipePlayback(private val view: ImageView) :
    View.OnAttachStateChangeListener {
    private var attachedTree: ViewTreeObserver? = null
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener {
        view.updateRecipeMotion()
    }
    private val visibility = ViewTreeObserver.OnGlobalLayoutListener {
        view.updateRecipeMotion()
    }

    override fun onViewAttachedToWindow(attached: View) {
        val tree = attached.viewTreeObserver
        attachedTree = tree
        tree.addOnWindowFocusChangeListener(focus)
        tree.addOnGlobalLayoutListener(visibility)
        view.updateRecipeMotion()
    }

    override fun onViewDetachedFromWindow(detached: View) {
        attachedTree?.takeIf(ViewTreeObserver::isAlive)?.let { tree ->
            tree.removeOnWindowFocusChangeListener(focus)
            tree.removeOnGlobalLayoutListener(visibility)
        }
        attachedTree = null
        setRecipeMotion(view.drawable as? Animatable, enabled = false)
    }
}

private fun ImageView.updateRecipeMotion() {
    setRecipeMotion(drawable as? Animatable, isAttachedToWindow && hasWindowFocus() && isShown)
}

internal fun setRecipeMotion(animation: Animatable?, enabled: Boolean) {
    when {
        animation == null || animation.isRunning == enabled -> Unit
        enabled -> animation.start()
        else -> animation.stop()
    }
}
