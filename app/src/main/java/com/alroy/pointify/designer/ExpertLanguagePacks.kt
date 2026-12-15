package com.alroy.pointify.designer

import android.content.res.AssetManager
import java.util.zip.GZIPInputStream

/** Versioned data in the signed APK, not model code or a network request. */
internal object ExpertLanguagePacks {
    private const val MAX_ENTRIES_PER_LANGUAGE = 40_000
    private const val MAX_LINE_LENGTH = 160

    fun read(assets: AssetManager): Map<String, String> = buildMap {
        for (locale in listOf("he", "es")) {
            assets.open("pointify-expert-language/$locale.tsv.gz").use { packed ->
                GZIPInputStream(packed).bufferedReader().useLines { lines ->
                    lines.forEachIndexed { index, line ->
                        require(index < MAX_ENTRIES_PER_LANGUAGE && line.length <= MAX_LINE_LENGTH)
                        val tab = line.indexOf('\t')
                        require(tab > 0 && tab < line.lastIndex)
                        put(line.substring(0, tab), line.substring(tab + 1))
                    }
                }
            }
        }
    }
}
