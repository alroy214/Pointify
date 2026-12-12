package com.alroy.pointify.engine

import android.view.MotionEvent
import android.view.PointerIcon
import java.lang.reflect.InvocationTargetException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface EngineResult {
    data object Submitted : EngineResult
    data class Failed(val reason: String) : EngineResult
}
interface PointerEngine {
    val available: Boolean
    val requiresBackgroundIpc: Boolean get() = false
    fun apply(icon: PointerIcon): EngineResult
    fun restore(): EngineResult
}

internal val PointerEngine.requestDispatcher
    get() = if (requiresBackgroundIpc) Dispatchers.IO else Dispatchers.Main.immediate

internal suspend fun PointerEngine.readAvailability(): Boolean =
    withContext(requestDispatcher) { available }

/** Independent implementation of the observed Samsung API signature. No input capture. */
class SamsungEngine : PointerEngine {
    private val setter = runCatching {
        PointerIcon::class.java.getMethod(
            "semSetDefaultPointerIcon",
            Int::class.javaPrimitiveType,
            PointerIcon::class.java
        )
    }.getOrNull()
    override val available: Boolean get() = setter != null

    // The optional injected AOSP implementation uses Binder; the OEM path stays on Main.
    override val requiresBackgroundIpc: Boolean get() = setter == null

    // Read-only discovery; do not invoke unknown hidden or privileged methods.
    fun describePointerApis(): String = listOf(
        PointerIcon::class.java,
        android.hardware.input.InputManager::class.java
    ).joinToString("\n") { type ->
        val methods = runCatching {
            (type.methods.toList() + type.declaredMethods.toList())
                .filter {
                    it.name.contains("pointer", ignoreCase = true) &&
                        (
                            it.name.contains("set", ignoreCase = true) ||
                                it.name.contains("display", ignoreCase = true)
                            )
                }
                .map { method ->
                    method.name + "(" +
                        method.parameterTypes.joinToString(", ") { it.simpleName } +
                        ")"
                }
                .distinct().sorted()
        }.getOrElse { listOf("Not visible: " + it.javaClass.simpleName) }
        type.simpleName + ": " + methods.joinToString("; ")
    }

    override fun apply(icon: PointerIcon) = set(icon)

    // Null clears Samsung's default-pointer override. A system TYPE_ARROW object
    // is a non-null override, not the operation that restores the default.
    override fun restore(): EngineResult = set(null)

    private fun set(icon: PointerIcon?): EngineResult {
        val method =
            setter ?: return EngineResult.Failed("Native pointer API not found on this firmware.")
        return try {
            method.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, icon)
            EngineResult.Submitted
        } catch (e: InvocationTargetException) {
            EngineResult.Failed(e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName)
        } catch (e: ReflectiveOperationException) {
            EngineResult.Failed(e.javaClass.simpleName)
        } catch (e: SecurityException) {
            EngineResult.Failed(e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            EngineResult.Failed(e.javaClass.simpleName)
        }
    }
}
