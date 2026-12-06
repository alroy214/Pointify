package com.alroy.pointify.engine

import android.view.PointerIcon
import android.view.MotionEvent

sealed interface EngineResult {
    data object Submitted : EngineResult
    data class Failed(val reason: String) : EngineResult
}
interface PointerEngine {
    val available: Boolean
    fun apply(icon: PointerIcon): EngineResult
    fun restore(): EngineResult
}
/** Independent implementation of the observed Samsung API signature. No input capture. */
class SamsungEngine : PointerEngine {
    private val setter = runCatching {
        PointerIcon::class.java.getMethod("semSetDefaultPointerIcon", Int::class.javaPrimitiveType, PointerIcon::class.java)
    }.getOrNull()
    override val available: Boolean get() = setter != null
    override fun apply(icon: PointerIcon) = set(icon)
    override fun restore() = set(null)
    private fun set(icon: PointerIcon?): EngineResult {
        val method = setter ?: return EngineResult.Failed("Native pointer API not found on this firmware.")
        return try {
            method.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, icon)
            EngineResult.Submitted
        } catch(e: Exception) { EngineResult.Failed(e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName) }
    }
}
