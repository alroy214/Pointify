package com.alroy.pointify.engine

import android.content.Context
import android.content.pm.PackageManager

/** Read-only capability contract. No communication commands or root dependency. */
object EnablerStatus {
    const val PACKAGE_NAME = "com.alroy.pointify.enabler"

    data class Snapshot(val installed: Boolean, val supported: Boolean, val active: Boolean)

    /** Deliberate fail-closed hook points. Only Enabler may attest a working backend. */
    // Stable callable hook ABI: an unhooked app must always return false.
    @Suppress("FunctionOnlyReturningConstant")
    @JvmStatic
    fun isSupported(): Boolean = false

    // Do not replace this method with a constant: Enabler intercepts this exact ABI.
    @Suppress("FunctionOnlyReturningConstant")
    @JvmStatic
    fun isActive(): Boolean = false

    fun read(context: Context): Snapshot {
        val installed = try {
            context.packageManager.getPackageInfo(PACKAGE_NAME, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        return snapshot(installed, isSupported(), isActive())
    }

    internal fun snapshot(installed: Boolean, supported: Boolean, active: Boolean): Snapshot =
        Snapshot(installed, installed && supported, installed && supported && active)
}
