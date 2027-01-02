package com.alroy.pointify.designer

import android.content.res.AssetManager

/** Exact localized UI phrases; the existing model lexicon still verifies every compiled word. */
internal val expertInspirationAliases = mapOf(
    "אש אדומה" to "red fire",
    "קרח כחול" to "blue ice",
    "עלה ירוק" to "green leaf",
    "כוכב לבן" to "white star",
    "חתול שחור" to "black cat",
    "פרח ורוד" to "pink flower",
    "fuego rojo" to "red fire",
    "hielo azul" to "blue ice",
    "hoja verde" to "green leaf",
    "estrella blanca" to "white star",
    "gato negro" to "black cat",
    "flor rosa" to "pink flower"
)

/** Versioned data in the signed APK, not model code or a network request. */
internal object ExpertLanguagePacks {
    private const val MAX_ENTRIES_PER_LANGUAGE = 40_000
    private const val MAX_LINE_LENGTH = 160
    private val locales = listOf("he", "es")

    fun read(assets: AssetManager): Map<String, String> = buildMap {
        val baseCounts = locales.associateWith { locale ->
            // AAPT decompresses source .tsv.gz files and strips their .gz suffix in the APK.
            readEntries(assets, "$locale.tsv", MAX_ENTRIES_PER_LANGUAGE) { source, target ->
                put(source, target)
            }
        }
        for (locale in locales) {
            val remaining = MAX_ENTRIES_PER_LANGUAGE - baseCounts.getValue(locale)
            readEntries(assets, "dbnary-$locale.tsv", remaining) { source, target ->
                // The separately attributed add-on never replaces a base-pack alias.
                if (!containsKey(source)) put(source, target)
            }
        }
        // Exact phrase translations only; do not infer from an ambiguous single-word alias.
        putAll(expertInspirationAliases)
    }

    private inline fun readEntries(
        assets: AssetManager,
        file: String,
        limit: Int,
        add: (source: String, target: String) -> Unit
    ): Int {
        var count = 0
        assets.open(
            "pointify-expert-language/$file"
        ).bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                require(count < limit && line.length <= MAX_LINE_LENGTH)
                val tab = line.indexOf('\t')
                require(tab > 0 && tab < line.lastIndex && tab == line.lastIndexOf('\t'))
                add(line.substring(0, tab), line.substring(tab + 1))
                count++
            }
        }
        return count
    }
}
