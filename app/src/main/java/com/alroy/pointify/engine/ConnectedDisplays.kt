package com.alroy.pointify.engine

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import java.security.MessageDigest

internal data class ConnectedDisplay(
    val id: Int,
    val name: String,
    val density: Float,
    val fingerprint: String?,
    val active: Boolean
)

/** Device-scoped, best-effort display identity; not a monitor serial number. */
internal object ConnectedDisplays {
    @SuppressLint("HardwareIds")
    fun read(context: Context): Map<Int, ConnectedDisplay> {
        val manager = requireNotNull(context.getSystemService(DisplayManager::class.java))
        val device = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        val screens = manager.displays.filter(::isCandidate).mapNotNull { display ->
            runCatching {
                ConnectedDisplay(
                    display.displayId,
                    display.name,
                    context.createDisplayContext(display).resources.displayMetrics.density,
                    device?.let { fingerprint(it, display) },
                    display.state == Display.STATE_ON
                )
            }.getOrNull()
        }
        val counts = screens.groupingBy { it.fingerprint }.eachCount()
        return screens.associate { screen ->
            screen.id to if (counts[screen.fingerprint] == 1) {
                screen
            } else {
                screen.copy(fingerprint = null)
            }
        }
    }

    private fun isCandidate(display: Display): Boolean =
        display.displayId == Display.DEFAULT_DISPLAY ||
            (
                display.flags and Display.FLAG_PRIVATE == 0 &&
                    display.flags and Display.FLAG_PRESENTATION != 0
                )

    private fun fingerprint(device: String, display: Display): String {
        val (manufacturer, productId) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val product = display.deviceProductInfo
            product?.manufacturerPnpId.orEmpty() to product?.productId.orEmpty()
        } else {
            "" to ""
        }
        val modes = display.supportedModes.map {
            val short = minOf(it.physicalWidth, it.physicalHeight)
            val long = maxOf(it.physicalWidth, it.physicalHeight)
            "${short}x$long"
        }.distinct().sorted().joinToString(",")
        val identity = listOf(
            device,
            (display.displayId == Display.DEFAULT_DISPLAY).toString(),
            display.name,
            manufacturer,
            productId,
            modes
        ).joinToString("\u0000")
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        return "v1:" + hash.joinToString("") { "%02x".format(it) }
    }
}
