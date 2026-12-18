package com.alroy.pointify.engine

import android.os.Build
import android.os.IBinder
import android.os.Parcel
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Read the pointer display through accessible platform metadata or the proven device fallback. */
internal object PointerDisplayCapability {
    private const val VERIFIED_API = 37
    private const val VERIFIED_TRANSACTION = 68
    private const val DESCRIPTOR = "android.hardware.input.IInputManager"

    private val namedDisplayReader by lazy { findNamedDisplayReader() }

    fun isSupported(): Boolean = namedDisplayReader != null || verifiedFallback()

    private fun verifiedFallback(): Boolean =
        Build.MODEL == "SM-X840" && Build.VERSION.SDK_INT == VERIFIED_API &&
            (Build.DISPLAY + Build.FINGERPRINT + Build.VERSION.INCREMENTAL)
                .contains("X840XXU2AZJA")

    private fun findNamedDisplayReader(): Pair<Method, Method>? = try {
        val type = Class.forName(DESCRIPTOR)
        val getter = type.getMethod("getDisplayIdForPointerIcon")
        val stub = Class.forName(DESCRIPTOR + "\$Stub")
        val asInterface = stub.getMethod("asInterface", IBinder::class.java)
        val matchesGetter = getter.returnType == Int::class.javaPrimitiveType &&
            !Modifier.isStatic(getter.modifiers)
        val matchesAdapter = Modifier.isStatic(asInterface.modifiers) &&
            asInterface.returnType == type
        if (matchesGetter && matchesAdapter) {
            asInterface to getter
        } else {
            null
        }
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun openInputBinder(): IBinder {
        check(isSupported())
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "input") as? IBinder
        checkNotNull(binder) { "Input binder unavailable" }
        check(binder.interfaceDescriptor == DESCRIPTOR)
        return binder
    }

    fun readPointerDisplay(binder: IBinder): Int {
        val named = namedDisplayReader
        if (named != null) {
            val (asInterface, getter) = named
            val input = checkNotNull(asInterface.invoke(null, binder))
            return getter.invoke(input) as Int
        }
        check(verifiedFallback())
        return readVerifiedPointerDisplay(binder)
    }

    private fun readVerifiedPointerDisplay(binder: IBinder): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            check(binder.transact(VERIFIED_TRANSACTION, data, reply, 0))
            reply.readException()
            return reply.readInt()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
