package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CatalogQuery
import com.alroy.pointify.community.DownloadedDesign

/** Keep the curated gallery available; a second page can contain the canonical publications. */
internal class LayeredExpertCatalog(
    private val presets: SparkExpertBoard,
    private val canonical: ExpertPublicCatalogSource
) : ExpertPublicCatalogSource {
    override suspend fun load(query: CatalogQuery, cursor: String?): ExpertPublicCatalogPage =
        when (cursor) {
            null -> presets.load(query, null).copy(next = FIRST_CANONICAL)
            FIRST_CANONICAL -> canonical.load(query, null)
            else -> canonical.load(query, cursor)
        }

    suspend fun openPreset(id: String): DownloadedDesign? =
        if (presetId.matches(id)) presets.open(id) else null

    companion object {
        private const val FIRST_CANONICAL = "canonical:first"
        private val presetId = Regex("b(?:0[1-9]|10)")
    }
}
