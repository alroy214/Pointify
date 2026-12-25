package com.alroy.pointify.core

import java.util.UUID

internal typealias RebindArchivedExpertRecipe =
    (RetainedExpertRecipe, ByteArray, String) -> RetainedExpertRecipe

internal suspend fun restoreStudioBackup(
    archive: StudioBackupArchive,
    restoreAppearance: Boolean,
    stageImage: (ByteArray) -> String,
    discardImage: (String) -> Unit,
    rebindRecipe: RebindArchivedExpertRecipe? = null,
    commit: suspend ((StudioState) -> StudioState) -> Unit
) {
    val ready = StudioBackups.preflight(archive.metadata, StudioState(), archive.images.keys)
    require(ready is StudioBackupPreflight.Ready)
    require(
        ready.newDesigns.mapNotNull { it.design.expertRecipe }.all { recipe ->
            recipe.matchesArchiveRaster(archive.images.getValue(recipe.imageId))
        }
    )
    val importedImages = mutableMapOf<String, String>()
    var committed = false
    try {
        ready.linkedImageIds.forEach { id ->
            importedImages[id] = stageImage(archive.images.getValue(id))
        }
        val records = ready.newDesigns.mapNotNull { it.design.expertRecipe }
        val recipes = records.associateWith { recipe ->
            val localId = importedImages.getValue(recipe.imageId)
            requireNotNull(rebindRecipe)(recipe, archive.images.getValue(recipe.imageId), localId)
                .also {
                    require(it == recipe.copy(imageId = localId, rasterSha256 = it.rasterSha256))
                }
        }
        commit { current ->
            current.withStudioBackup(ready, importedImages, recipes, restoreAppearance)
        }
        committed = true
    } finally {
        if (!committed) importedImages.values.forEach { runCatching { discardImage(it) } }
    }
}

private fun StudioState.withStudioBackup(
    ready: StudioBackupPreflight.Ready,
    images: Map<String, String>,
    recipes: Map<RetainedExpertRecipe, RetainedExpertRecipe>,
    restoreAppearance: Boolean
): StudioState {
    val reserved = (saved + ready.newDesigns).mapTo(mutableSetOf()) { it.id }
    val existing = saved.mapTo(mutableSetOf()) { it.id }
    val ids = ready.newDesigns.associate {
        it.id to
            if (it.id in existing) freshId(reserved) else it.id
    }
    val newDesigns = ready.newDesigns.map {
        it.copy(
            id = ids.getValue(it.id),
            design = it.design.copy(
                imageId = it.design.imageId?.let { id -> images.getValue(id) },
                expertRecipe = it.design.expertRecipe?.let(recipes::getValue)
            )
        )
    }
    val updated = copy(
        saved = saved + newDesigns,
        favorites = favorites + ready.favoritesToAdd.map { ids[it] ?: it }
    )
    if (!restoreAppearance) return updated
    return updated.copy(
        theme = ready.settingsForReview.theme,
        dynamic = ready.settingsForReview.dynamic,
        appearance = ready.settingsForReview.appearance,
        customColors = (customColors + ready.settingsForReview.personalColors)
            .distinct().take(PointerLimits.MAX_PERSONAL_COLORS)
    )
}

internal fun PointerDesign.withRestoredImageId(restored: String?): PointerDesign = copy(
    imageId = restored,
    expertRecipe = expertRecipe?.copy(imageId = requireNotNull(restored))
)

private fun freshId(reserved: MutableSet<String>): String =
    generateSequence { UUID.randomUUID().toString() }.first { reserved.add(it) }
