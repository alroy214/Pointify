package com.alroy.pointify.community.firebase

import kotlinx.coroutines.CancellationException

/**
 * Pending lifecycle seam for the native, signed Preview host. This makes no capability decision:
 * callers still need a trusted issuer, challenge attestor and signed Preview transport, and
 * Firebase ownership/visibility remains authoritative on the server.
 *
 * Supply a non-suspending read of the *same* underlying verified FirebaseUser object from the
 * existing named Preview session, not a value recreated from a UID. Invalidate directly on
 * auth sign-out/replacement and host suspension even if an account later has the same UID.
 */
internal class NativePreviewVisibilitySession<T : Any>(
    private val enabled: Boolean = false,
    private val currentVerifiedPreviewUser: () -> T?,
    private val readIdToken: suspend (T) -> String?
) {
    private val lock = Any()
    private var active: Entry<T>? = null
    private var closed = false

    fun currentBinding(): PreviewPrivacyBinding? = synchronized(lock) {
        if (!enabled || closed) return@synchronized null
        val current = readCurrent()
        if (current == null) {
            active = null
            return@synchronized null
        }
        val entry = active?.takeIf { it.user === current } ?: create(current).also { active = it }
        entry.binding
    }

    /** Clear the old authorization on transition before mounting another account binding. */
    fun invalidate() = synchronized(lock) {
        active = null
    }

    /** Do not reconstruct another binding after the host has detached. */
    fun close() = synchronized(lock) {
        closed = true
        active = null
    }

    private fun create(user: T): Entry<T> {
        val entry = Entry(user)
        entry.binding = PreviewPrivacyBinding {
            if (!isCurrent(entry)) null else readIdToken(user)?.takeIf { isCurrent(entry) }
        }
        return entry
    }

    private fun isCurrent(entry: Entry<T>): Boolean = synchronized(lock) {
        if (closed || active !== entry) return@synchronized false
        if (readCurrent() === entry.user) return@synchronized true
        active = null
        false
    }

    // A torn or failed auth read cannot resurrect the old generation on the next call.
    private fun readCurrent(): T? = try {
        currentVerifiedPreviewUser()
    } catch (error: CancellationException) {
        active = null
        throw error
    } catch (_: Exception) {
        active = null
        null
    }

    private class Entry<T>(val user: T) {
        lateinit var binding: PreviewPrivacyBinding
    }
}
