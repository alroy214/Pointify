package com.alroy.pointify.core

/** Portable metadata shared by future local backup and account storage, not a StudioState dump. */
internal data class StudioBackup(
    val version: Int,
    val saved: List<SavedPointer>,
    val favorites: Set<String>,
    val settings: StudioBackupSettings,
    val linkedImageIds: Set<String>
)

internal data class StudioBackupSettings(
    val theme: ThemeMode,
    val dynamic: Boolean,
    val appearance: Appearance,
    val personalColors: List<Int>
)

internal enum class StudioBackupError {
    UnsupportedVersion,
    InvalidDesign,
    DuplicateDesign,
    InvalidFavorite,
    InvalidSettings,
    InvalidImageReferences,
    MissingImage,
    ConflictingDesign
}

/** Review only: no file writes, account access, state changes, or native pointer operations. */
internal sealed interface StudioBackupPreflight {
    data class Ready(
        val newDesigns: List<SavedPointer>,
        val favoritesToAdd: Set<String>,
        val settingsForReview: StudioBackupSettings,
        val linkedImageIds: Set<String>
    ) : StudioBackupPreflight

    data class Rejected(val reason: StudioBackupError) : StudioBackupPreflight
}

internal object StudioBackups {
    const val LEGACY_VERSION = 1
    const val RECIPE_VERSION = 2
    const val VERSION = 3

    fun versionFor(saved: List<SavedPointer>): Int =
        if (saved.any { it.design.expertRecipe != null }) VERSION else LEGACY_VERSION
    private val idPattern = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    private val builtInIds = Presets.all.mapTo(mutableSetOf()) { it.id }

    fun capture(state: StudioState): StudioBackup {
        val designs = state.saved.toList()
        val eligibleFavorites = designs.mapTo(builtInIds.toMutableSet()) { it.id }
        return StudioBackup(
            version = versionFor(designs),
            saved = designs,
            favorites = state.favorites.intersect(eligibleFavorites),
            settings = StudioBackupSettings(
                state.theme,
                state.dynamic,
                state.appearance,
                state.customColors.toList()
            ),
            linkedImageIds = imagesReferencedBy(designs)
        )
    }

    /** [verifiedBackupImageIds] comes from decoded backup images, never existing destination files. */
    fun preflight(
        backup: StudioBackup,
        current: StudioState,
        verifiedBackupImageIds: Set<String>
    ): StudioBackupPreflight {
        val saved = backup.saved.toList()
        val designIds = saved.mapTo(mutableSetOf()) { it.id }
        val references = imagesReferencedBy(saved)
        val settings = backup.settings.copy(
            personalColors = backup.settings.personalColors.toList()
        )
        val favorites = backup.favorites.toSet()
        val error = archiveVersionError(backup.version, saved) ?: when {
            saved.any { !isValid(it) } -> StudioBackupError.InvalidDesign
            saved.size != designIds.size -> StudioBackupError.DuplicateDesign
            favorites.any {
                it !in designIds && it !in builtInIds
            } -> StudioBackupError.InvalidFavorite
            !isValid(settings) -> StudioBackupError.InvalidSettings
            references != backup.linkedImageIds -> StudioBackupError.InvalidImageReferences
            !verifiedBackupImageIds.containsAll(references) -> StudioBackupError.MissingImage
            current.saved.any { it.id in designIds } -> StudioBackupError.ConflictingDesign
            else -> null
        }
        return if (error != null) {
            StudioBackupPreflight.Rejected(error)
        } else {
            StudioBackupPreflight.Ready(saved, favorites - current.favorites, settings, references)
        }
    }

    private fun archiveVersionError(version: Int, saved: List<SavedPointer>): StudioBackupError? {
        val recipes = saved.mapNotNull { it.design.expertRecipe }
        return when {
            version !in LEGACY_VERSION..VERSION -> StudioBackupError.UnsupportedVersion
            version == LEGACY_VERSION && recipes.isNotEmpty() -> StudioBackupError.InvalidDesign
            version == RECIPE_VERSION && recipes.any { recipe ->
                recipe.originalRasterSha256 != recipe.rasterSha256
            } -> StudioBackupError.InvalidDesign
            else -> null
        }
    }

    private fun imagesReferencedBy(saved: List<SavedPointer>): Set<String> =
        saved.mapNotNullTo(mutableSetOf()) { it.design.imageId }

    private fun isValid(pointer: SavedPointer): Boolean = idPattern.matches(pointer.id) &&
        pointer.name == runCatching { validateProfileName(pointer.name) }.getOrNull() &&
        pointer.design == pointer.design.validated() &&
        (pointer.design.imageId?.let { idPattern.matches(it) } ?: true)

    private fun isValid(settings: StudioBackupSettings): Boolean =
        settings.personalColors.size <= PointerLimits.MAX_PERSONAL_COLORS &&
            settings.appearance.textScale in PointerLimits.TEXT_SCALE &&
            settings.appearance.uiScale in PointerLimits.UI_SCALE
}
