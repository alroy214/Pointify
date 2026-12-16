package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CatalogQuery
import com.alroy.pointify.community.GalleryDesign

/** Only a trusted service can filter the Expert index by its current publication and moderation state. */
fun interface ExpertPublicCatalogSource {
    suspend fun load(query: CatalogQuery, cursor: String?): ExpertPublicCatalogPage
}

data class ExpertPublicCatalogPage(
    val designs: List<GalleryDesign>,
    val next: String?,
)
