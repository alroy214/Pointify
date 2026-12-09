package com.alroy.pointify

import android.content.Context
import android.content.pm.PackageManager
import java.io.IOException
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
    val notify: Boolean = false
)

internal data class UpdateSnapshot(val checkedAt: Long, val releases: List<AppRelease>)

internal class AppUpdateStore(context: Context) {
    private val prefs = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)

    fun settings() = UpdatePreferences(
        channel = AppReleaseChannel.entries.firstOrNull {
            it.name == prefs.getString("channel", null)
        } ?: AppReleaseChannel.STABLE,
        automatic = prefs.getBoolean("automatic", false),
        frequency = UpdateFrequency.entries.firstOrNull {
            it.name == prefs.getString("frequency", null)
        } ?: UpdateFrequency.DAILY,
        wifiOnly = prefs.getBoolean("wifiOnly", true),
        notify = prefs.getBoolean("notify", false)
    )

    fun save(value: UpdatePreferences) {
        prefs.edit().putString("channel", value.channel.name)
            .putBoolean("automatic", value.automatic)
            .putString("frequency", value.frequency.name)
            .putBoolean("wifiOnly", value.wifiOnly)
            .putBoolean("notify", value.notify).apply()
    }

    fun snapshot(channel: AppReleaseChannel): UpdateSnapshot? = try {
        val json = JSONObject(prefs.getString("result-${channel.name}", "{}").orEmpty())
        val list = json.getJSONArray("releases")
        val releases = (0 until list.length()).mapNotNull { index ->
            val item = list.getJSONObject(index)
            StableReleaseVersion.parse(item.getString("version"))?.let { version ->
                AppRelease(
                    version,
                    item.getString("title"),
                    item.getString("notes"),
                    item.getString("published"),
                    item.getLong("bytes")
                )
            }
        }
        UpdateSnapshot(json.getLong("checkedAt"), releases)
    } catch (_: JSONException) {
        null
    }

    fun record(channel: AppReleaseChannel, snapshot: UpdateSnapshot) {
        val releases = JSONArray()
        snapshot.releases.forEach { release ->
            releases.put(
                JSONObject().put("version", release.version.toString())
                    .put("title", release.title).put("notes", release.notes)
                    .put("published", release.published).put("bytes", release.bytes)
            )
        }
        val json = JSONObject().put("checkedAt", snapshot.checkedAt).put("releases", releases)
        prefs.edit().putString("result-${channel.name}", json.toString()).apply()
    }

    fun wasNotified(channel: AppReleaseChannel, version: StableReleaseVersion): Boolean =
        prefs.getString("notified-${channel.name}", null) == version.toString()

    fun markNotified(channel: AppReleaseChannel, version: StableReleaseVersion) {
        prefs.edit().putString("notified-${channel.name}", version.toString()).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }
}

internal object AppUpdates {
    private val mutex = Mutex()
    private const val MAIN_PACKAGE = "com.alroy.pointify"
    private const val ENABLED_META = "com.alroy.pointify.UPDATER_ENABLED"

    fun enabled(context: Context): Boolean = context.packageManager.getApplicationInfo(
        context.packageName,
        PackageManager.GET_META_DATA
    ).metaData?.getBoolean(ENABLED_META, false) == true

    fun canUpdate(context: Context): Boolean =
        enabled(context) && context.packageName == MAIN_PACKAGE

    fun installedName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    suspend fun check(context: Context, channel: AppReleaseChannel): UpdateSnapshot =
        mutex.withLock {
            if (!enabled(context)) throw IOException("Updater disabled")
            val snapshot =
                UpdateSnapshot(System.currentTimeMillis(), AppUpdateChecker.history(channel))
            AppUpdateStore(context).record(channel, snapshot)
            snapshot
        }
}
