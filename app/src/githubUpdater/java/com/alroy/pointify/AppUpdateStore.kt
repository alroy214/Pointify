package com.alroy.pointify

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val DAYS_PER_WEEK = 7L

internal enum class UpdateFrequency(val days: Long) {
    DAILY(1),
    WEEKLY(DAYS_PER_WEEK)
}

internal data class UpdatePreferences(
    val channel: AppReleaseChannel = AppReleaseChannel.STABLE,
    val automatic: Boolean = false,
    val frequency: UpdateFrequency = UpdateFrequency.DAILY,
    val wifiOnly: Boolean = true,
    val notify: Boolean = false,
    val customSource: String = "",
    val sourceRevision: String = ""
) {
    private fun sameSource(other: UpdatePreferences): Boolean = channel == other.channel &&
        (channel != AppReleaseChannel.CUSTOM || customSource == other.customSource)

    fun savedAfter(previous: UpdatePreferences, newRevision: () -> String): UpdatePreferences =
        copy(sourceRevision = if (sameSource(previous)) previous.sourceRevision else newRevision())

    fun isCurrentSource(requested: UpdatePreferences): Boolean =
        sourceRevision == requested.sourceRevision && sameSource(requested)
}

internal data class UpdateSnapshot(val checkedAt: Long, val releases: List<AppRelease>)

internal class AppUpdateStore(private val context: Context) {
    private companion object {
        val writeLock = Any()
    }

    private val prefs = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)

    fun settings(): UpdatePreferences = synchronized(writeLock) {
        UpdatePreferences(
            channel = AppReleaseChannel.entries.firstOrNull {
                it.name == prefs.getString("channel", null)
            } ?: AppReleaseChannel.STABLE,
            automatic = prefs.getBoolean("automatic", false),
            frequency = UpdateFrequency.entries.firstOrNull {
                it.name == prefs.getString("frequency", null)
            } ?: UpdateFrequency.DAILY,
            wifiOnly = prefs.getBoolean("wifiOnly", true),
            notify = prefs.getBoolean("notify", false),
            customSource = prefs.getString("customSource", "").orEmpty(),
            sourceRevision = prefs.getString("sourceRevision", "").orEmpty()
        )
    }

    fun save(requested: UpdatePreferences): UpdatePreferences = synchronized(writeLock) {
        val value = requested.savedAfter(settings()) { UUID.randomUUID().toString() }
        prefs.edit().putString("channel", value.channel.name)
            .putBoolean("automatic", value.automatic)
            .putString("frequency", value.frequency.name)
            .putBoolean("wifiOnly", value.wifiOnly)
            .putBoolean("notify", value.notify)
            .putString("customSource", value.customSource)
            .putString("sourceRevision", value.sourceRevision).apply()
        value
    }

    fun snapshot(settings: UpdatePreferences): UpdateSnapshot? = try {
        val json = JSONObject(prefs.getString("result-${settings.channel.name}", "{}").orEmpty())
        if (settings.channel == AppReleaseChannel.CUSTOM &&
            json.optString("source") != settings.customSource
        ) {
            throw JSONException("Stale custom source")
        }
        val list = json.getJSONArray("releases")
        val releases = (0 until list.length()).mapNotNull { index ->
            val item = list.getJSONObject(index)
            StableReleaseVersion.parse(item.getString("version"))?.let { version ->
                AppRelease(
                    version,
                    item.getString("title"),
                    item.getString("notes"),
                    item.getString("published"),
                    item.getLong("bytes"),
                    item.optString("releaseUrl").takeIf { it.isNotBlank() },
                    item.optString("downloadUrl").takeIf { it.isNotBlank() },
                    item.optString("sha256").takeIf { it.isNotBlank() },
                    item.optString("versionName").takeIf { it.isNotBlank() },
                    item.optLong("versionCode").takeIf { it > 0 }
                )
            }
        }
        UpdateSnapshot(json.getLong("checkedAt"), releases)
    } catch (_: JSONException) {
        null
    }

    /** Observe only the selected source's stored result; never start a fetch from the UI. */
    fun observeSnapshot(
        requested: () -> UpdatePreferences,
        onSnapshot: (UpdateSnapshot?) -> Unit
    ): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            val source = requested()
            if (key == "result-${source.channel.name}" && settings().isCurrentSource(source)) {
                onSnapshot(snapshot(source))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val source = requested()
        if (settings().isCurrentSource(source)) onSnapshot(snapshot(source))
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun ensureCurrentSource(requested: UpdatePreferences) {
        if (!settings().isCurrentSource(requested)) throw IOException("Update source changed")
    }

    fun recordIfCurrent(requested: UpdatePreferences, snapshot: UpdateSnapshot) {
        synchronized(writeLock) {
            if (settings().isCurrentSource(requested)) record(requested, snapshot)
        }
    }

    private fun record(settings: UpdatePreferences, snapshot: UpdateSnapshot) {
        val releases = JSONArray()
        snapshot.releases.forEach { release ->
            releases.put(
                JSONObject().put("version", release.version.toString())
                    .put("title", release.title).put("notes", release.notes)
                    .put("published", release.published).put("bytes", release.bytes)
                    .put("releaseUrl", release.customReleaseUrl.orEmpty())
                    .put("downloadUrl", release.customDownloadUrl.orEmpty())
                    .put("sha256", release.sha256.orEmpty())
                    .put("versionName", release.apkVersionName.orEmpty())
                    .put("versionCode", release.apkVersionCode ?: 0L)
            )
        }
        val json = JSONObject().put("checkedAt", snapshot.checkedAt).put("releases", releases)
        if (settings.channel == AppReleaseChannel.CUSTOM) json.put("source", settings.customSource)
        prefs.edit().putString("result-${settings.channel.name}", json.toString()).apply()
    }

    private fun notificationIdentity(settings: UpdatePreferences, release: AppRelease) =
        UpdateNotificationPolicy.identity(
            settings,
            release,
            OfficialPreviewUpdateSource.selected(context.packageName, settings.channel)
        )

    fun wasNotified(settings: UpdatePreferences, release: AppRelease): Boolean =
        prefs.getString("notified-${settings.channel.name}", null) ==
            notificationIdentity(settings, release)

    fun markNotified(settings: UpdatePreferences, release: AppRelease) {
        prefs.edit().putString(
            "notified-${settings.channel.name}",
            notificationIdentity(settings, release)
        ).apply()
    }

    fun clear() {
        synchronized(writeLock) {
            prefs.edit().clear().putString("sourceRevision", UUID.randomUUID().toString()).apply()
        }
        UpdateNotification.clear(context)
    }
}

internal const val MAIN_UPDATE_PACKAGE = "com.alroy.pointify"
internal const val PREVIEW_UPDATE_PACKAGE = "com.alroy.pointify.preview"

internal object AppUpdates {
    private val mutex = Mutex()
    private const val ENABLED_META = "com.alroy.pointify.UPDATER_ENABLED"

    fun enabled(context: Context): Boolean = context.packageManager.getApplicationInfo(
        context.packageName,
        PackageManager.GET_META_DATA
    ).metaData?.getBoolean(ENABLED_META, false) == true

    fun canUpdate(context: Context, channel: AppReleaseChannel? = null): Boolean {
        val main = context.packageName == MAIN_UPDATE_PACKAGE
        val previewCustom =
            context.packageName == PREVIEW_UPDATE_PACKAGE && channel == AppReleaseChannel.CUSTOM
        val officialPreview = OfficialPreviewUpdateSource.selected(context.packageName, channel)
        return enabled(context) && (main || previewCustom || officialPreview)
    }

    fun installedName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    fun installedChannel(context: Context): Int {
        if (context.packageName != MAIN_UPDATE_PACKAGE) return R.string.updates_main_preview_channel
        val info = context.packageManager.getApplicationInfo(
            context.packageName,
            PackageManager.GET_META_DATA
        )
        return when (info.metaData?.getString("com.alroy.pointify.RELEASE_CHANNEL")) {
            "stable" -> R.string.updates_stable_channel
            "preview" -> R.string.updates_main_preview_channel
            "custom" -> R.string.updates_custom_channel
            else -> R.string.updates_unknown_channel
        }
    }

    suspend fun check(context: Context, settings: UpdatePreferences): UpdateSnapshot =
        mutex.withLock {
            if (!enabled(context)) throw IOException("Updater disabled")
            val store = AppUpdateStore(context)
            store.ensureCurrentSource(settings)
            val releases = AppUpdateChecker.history(settings, context.packageName)
            val snapshot = UpdateSnapshot(System.currentTimeMillis(), releases)
            store.recordIfCurrent(settings, snapshot)
            snapshot
        }

    /** Never queue an automatic discovery behind a manual one or retain a stale source. */
    suspend fun checkForeground(
        context: Context,
        settings: UpdatePreferences,
        allowed: () -> Boolean
    ): UpdateSnapshot? {
        if (!allowed() || !mutex.tryLock()) return null
        return try {
            if (canUpdate(context, settings.channel)) {
                readForeground(context, settings, allowed)
            } else {
                null
            }
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun readForeground(
        context: Context,
        settings: UpdatePreferences,
        allowed: () -> Boolean
    ): UpdateSnapshot? {
        val store = AppUpdateStore(context)
        val current = { allowed() && store.settings().isCurrentSource(settings) }
        if (!current()) return null
        val releases = AppUpdateChecker.history(settings, context.packageName, current)
        return if (current()) {
            val snapshot = UpdateSnapshot(System.currentTimeMillis(), releases)
            store.recordIfCurrent(settings, snapshot)
            snapshot.takeIf { current() }
        } else {
            null
        }
    }
}
