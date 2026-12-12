package com.alroy.pointify

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi

private const val LANGUAGE_PREFERENCES = "pointify_language"
private const val LANGUAGE_TAG = "language_tag"

internal fun bundledAppLanguageTags(context: Context): Set<String> =
    context.getString(R.string.pointify_bundled_language_tags).split(',').toSet()

private fun canonicalTag(tag: String): String = if (tag == "iw") "he" else tag

private fun prefs(context: Context) =
    context.getSharedPreferences(LANGUAGE_PREFERENCES, Context.MODE_PRIVATE)

private fun legacyAppLanguageTag(context: Context): String =
    canonicalTag(prefs(context).getString(LANGUAGE_TAG, "").orEmpty())
        .takeIf { it in bundledAppLanguageTags(context) }.orEmpty()

internal fun legacyAppLanguageContext(context: Context): Context {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return context
    val tag = legacyAppLanguageTag(context)
    return if (tag.isEmpty()) {
        context
    } else {
        val config = Configuration()
        config.setLocales(LocaleList.forLanguageTags(tag))
        context.createConfigurationContext(config)
    }
}

internal fun currentAppLanguageTag(context: Context): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Api33Language.tag(context)
    } else {
        legacyAppLanguageTag(context)
    }

internal fun changeAppLanguage(activity: Activity, tag: String) {
    if (tag.isNotEmpty() && tag !in bundledAppLanguageTags(activity)) return
    if (tag == currentAppLanguageTag(activity)) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Api33Language.change(activity, tag)
    } else {
        prefs(activity).edit().putString(LANGUAGE_TAG, tag).apply()
        activity.recreate()
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object Api33Language {
    private fun manager(context: Context): LocaleManager =
        checkNotNull(context.getSystemService(LocaleManager::class.java))

    fun tag(context: Context): String =
        canonicalTag(manager(context).applicationLocales.get(0)?.language.orEmpty())

    fun change(context: Context, tag: String) {
        manager(context).applicationLocales = LocaleList.forLanguageTags(tag)
    }
}
