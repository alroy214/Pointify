package com.alroy.pointify

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.view.PointerIcon
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Reflection uses only the retained host ABI, not obfuscated implementation internals. */
@RunWith(AndroidJUnit4::class)
class EnablerReleaseProbe {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val uri = Uri.parse("content://com.alroy.pointify.enabler.bridge")
    private val descriptor = "com.alroy.pointify.enabler.internal.v2"

    private fun requireRelease() {
        assertEquals("com.alroy.pointify", context.packageName)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
    }

    private fun connect(): IBinder =
        requireNotNull(context.contentResolver.call(uri, "connect", null, null)?.getBinder("endpoint"))

    private fun call(endpoint: IBinder, code: Int, token: String = descriptor, body: Parcel.() -> Unit = {}): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(token)
            data.body()
            assertTrue(endpoint.transact(code, data, reply, 0))
            reply.readException()
            return reply.readInt() == 1
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Test fun signedReleaseHostAndProtocol() {
        requireRelease()
        val loader = context.classLoader
        val status = Class.forName("com.alroy.pointify.engine.EnablerStatus", false, loader)
        assertEquals(true, status.getDeclaredMethod("isActive").invoke(null))
        val engineClass = Class.forName("com.alroy.pointify.engine.SamsungEngine", false, loader)
        val engine = engineClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val submitted = Class.forName("com.alroy.pointify.engine.EngineResult\$Submitted", false, loader)
            .getField("INSTANCE").get(null)
        val restore = engineClass.getDeclaredMethod("restore")
        val apply = engineClass.getDeclaredMethod("apply", PointerIcon::class.java)
        assertEquals(true, engineClass.getDeclaredMethod("getAvailable").invoke(engine))
        val endpoint = connect()
        val statusCode = IBinder.FIRST_CALL_TRANSACTION
        val applyCode = statusCode + 1
        val restoreCode = statusCode + 2
        assertTrue(call(endpoint, statusCode))
        assertFalse(call(endpoint, statusCode) { writeInt(123) })
        assertFalse(call(endpoint, restoreCode) { writeLong(SystemClock.elapsedRealtime() - 1) })
        assertFalse(call(endpoint, restoreCode) { writeLong(SystemClock.elapsedRealtime() + 60_000) })
        assertFalse(call(endpoint, restoreCode) { writeLong(SystemClock.elapsedRealtime() + 4000); writeInt(123) })
        assertFalse(call(endpoint, applyCode) {
            writeLong(SystemClock.elapsedRealtime() + 4000)
            writeByteArray(byteArrayOf(1, 2, 3))
        })
        assertFalse(call(endpoint, applyCode) {
            writeLong(SystemClock.elapsedRealtime() + 4000)
            writeByteArray(ByteArray(650_000))
        })
        try {
            call(endpoint, statusCode, "com.alroy.pointify.enabler.internal.v1")
            fail("Obsolete protocol accepted")
        } catch (_: SecurityException) { }
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        try {
            assertEquals(submitted, apply.invoke(engine, PointerIcon.create(bitmap, 24f, 24f)))
            Thread.sleep(1000)
        } finally {
            assertEquals(submitted, restore.invoke(engine))
            Thread.sleep(1000)
        }
    }

    @Test fun wrongSignerCannotConnect() {
        requireRelease()
        try {
            context.contentResolver.call(uri, "connect", null, null)
            fail("Wrong certificate accepted for exact host package")
        } catch (_: SecurityException) { }
    }
}
