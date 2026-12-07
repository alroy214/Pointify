package com.alroy.pointify.community.firebase

/** Small session-local cache for public display labels only. Never caches access decisions. */
internal class DisplayNameCache(
    private val capacity: Int = 100,
    private val ttlMs: Long = 60_000,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private data class Entry(val value: String, val time: Long)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    init { require(capacity > 0 && ttlMs > 0) }
    @Synchronized fun get(key: String): String? {
        val entry = entries[key] ?: return null
        val age = now() - entry.time
        if (age !in 0 until ttlMs) { entries.remove(key); return null }
        return entry.value
    }
    @Synchronized fun put(key: String, value: String) {
        entries[key] = Entry(value, now())
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }
    @Synchronized fun clear() = entries.clear()
}
