package com.alroy.pointify

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import com.alroy.pointify.core.DEFAULT_MICRO_POINTER_SIZE
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.RETAINED_EXPERT_TOKEN_COUNT
import com.alroy.pointify.core.RetainedExpertRecipe
import com.alroy.pointify.core.Shape
import com.alroy.pointify.core.StudioState

/**
 * Saveable editor session. The Home selection, editing candidate
 * and library identity deliberately have independent lifetimes.
 *
 * Save only bounded scalar data, never bitmaps, native handles or jobs.
 * Restoring the editor does not submit or preview a native pointer.
 */
internal class StudioEditorState(initial: StudioState) {
    val history = EditorHistory()
    val homeDraft = mutableStateOf(initial.draft)
    val homeProfileId = mutableStateOf(initial.activeProfileId)
    val draft = mutableStateOf(initial.draft)
    val savedDraft = mutableStateOf(initial.draft)
    val activeProfileId = mutableStateOf(initial.activeProfileId)
    private val homeLocalAuthoring = mutableStateOf(
        if (initial.activeProfileId == null) {
            initial.draft == StudioState().draft
        } else {
            initial.saved.any { it.id == initial.activeProfileId && it.canPublishFromStudio }
        }
    )
    var localAuthoring = homeLocalAuthoring.value
        private set

    val isDirty: Boolean
        get() = draft.value != savedDraft.value

    fun restoreFromHome() {
        select(homeDraft.value, homeProfileId.value, homeLocalAuthoring.value)
    }

    fun select(design: PointerDesign, profileId: String?, local: Boolean = false) {
        localAuthoring = local
        history.clear()
        draft.value = design
        savedDraft.value = design
        activeProfileId.value = profileId
    }

    fun adjustHome(design: PointerDesign) {
        homeDraft.value = design
        savedDraft.value = design
    }

    fun importImage(id: String) {
        localAuthoring = false
        history.clear()
        activeProfileId.value = null
        draft.value = draft.value.copy(imageId = id, hotspotX = .5f, hotspotY = .5f).validated()
    }

    fun markSaved(design: PointerDesign, profileId: String) {
        history.checkpoint()
        savedDraft.value = design
        activeProfileId.value = profileId
    }

    fun markApplied(design: PointerDesign, profileId: String?) {
        homeDraft.value = design
        homeProfileId.value = profileId
        homeLocalAuthoring.value = localAuthoring && design.imageId == null
    }

    fun edit(design: PointerDesign) {
        history.record(draft.value, design)
        draft.value = design
    }

    fun undo() {
        history.undo(draft.value)?.let { draft.value = it }
    }

    fun redo() {
        history.redo(draft.value)?.let { draft.value = it }
    }

    fun removeProfile(profileId: String) {
        if (activeProfileId.value == profileId) activeProfileId.value = null
        if (homeProfileId.value == profileId) homeProfileId.value = null
    }

    fun reset(defaultDesign: PointerDesign) {
        localAuthoring = true
        markApplied(defaultDesign, null)
        restoreFromHome()
    }

    companion object {
        private const val SCHEMA_VERSION = 6
        private const val RECIPE_FREE_SCHEMA_VERSION = 5
        private const val AXIS_SCHEMA_VERSION = 4
        private const val LEGACY_SCHEMA_VERSION = 3
        private const val LEGACY_DESIGN_FIELDS = 9
        private const val IMAGE_ID_FIELD = LEGACY_DESIGN_FIELDS - 1
        private const val AXIS_DESIGN_FIELDS = LEGACY_DESIGN_FIELDS + 5
        private const val RECIPE_FREE_DESIGN_FIELDS = AXIS_DESIGN_FIELDS + 3
        private const val RECIPE_FIELDS = 4 + RETAINED_EXPERT_TOKEN_COUNT
        private const val DESIGN_FIELDS = RECIPE_FREE_DESIGN_FIELDS + RECIPE_FIELDS
        private const val UNSET_OPTIONAL_VALUE = -1f
        private const val PROFILE_FIELDS = 1 + 3 * DESIGN_FIELDS
        private const val BASE_FIELDS = PROFILE_FIELDS + 4
        private const val HOME_AUTHORING_FIELD = PROFILE_FIELDS + 2
        private const val DRAFT_AUTHORING_FIELD = PROFILE_FIELDS + 3
        private const val MAX_ID_LENGTH = 128

        private fun encode(design: PointerDesign): List<Any> = listOf(
            design.shape.name, design.fill, design.outline, design.sizeDp,
            design.strokeDp, design.opacity, design.hotspotX, design.hotspotY,
            design.imageId.orEmpty(), design.microPointer,
            encodeMiniAxis(design.microPointerX), encodeMiniAxis(design.microPointerY),
            design.defaultScale, design.externalScaleOverride ?: UNSET_OPTIONAL_VALUE,
            design.microPointerStyle.name, design.microPointerSavedShape?.name.orEmpty(),
            design.microPointerSize
        ) + encodeRecipe(design.expertRecipe)

        private fun encodeRecipe(recipe: RetainedExpertRecipe?): List<Any> = if (recipe == null) {
            listOf("", "", "", -1L) + List(RETAINED_EXPERT_TOKEN_COUNT) { 0L }
        } else {
            listOf(recipe.imageId, recipe.rasterSha256, recipe.originalRasterSha256, recipe.seed) +
                recipe.tokens
        }

        private fun decodeRecipe(
            values: List<Any>,
            offset: Int,
            imageId: String?
        ): RetainedExpertRecipe? {
            val recipeImage = values[offset] as String
            val digest = values[offset + 1] as String
            val original = values[offset + 2] as String
            val seed = values[offset + 3] as Long
            val tokens = List(RETAINED_EXPERT_TOKEN_COUNT) { values[offset + 4 + it] as Long }
            if (recipeImage.isEmpty()) {
                require(
                    digest.isEmpty() && original.isEmpty() && seed == -1L && tokens.all { it == 0L }
                )
                return null
            }
            require(recipeImage == imageId)
            return RetainedExpertRecipe(recipeImage, digest, seed, tokens, original)
        }

        private fun decode(values: List<Any>, offset: Int): PointerDesign = PointerDesign(
            shape = Shape.valueOf(values[offset] as String),
            fill = values[offset + 1] as Int,
            outline = values[offset + 2] as Int,
            sizeDp = values[offset + 3] as Float,
            strokeDp = values[offset + 4] as Float,
            opacity = values[offset + 5] as Float,
            hotspotX = values[offset + 6] as Float,
            hotspotY = values[offset + 7] as Float,
            imageId = (values[offset + IMAGE_ID_FIELD] as String).ifEmpty { null },
            microPointer = values[offset + LEGACY_DESIGN_FIELDS] as Boolean,
            microPointerX = decodeMiniAxis(values[offset + LEGACY_DESIGN_FIELDS + 1]),
            microPointerY = decodeMiniAxis(values[offset + LEGACY_DESIGN_FIELDS + 2]),
            defaultScale = values[offset + LEGACY_DESIGN_FIELDS + 3] as Float,
            externalScaleOverride = (values[offset + LEGACY_DESIGN_FIELDS + 4] as Float)
                .takeUnless { it == UNSET_OPTIONAL_VALUE },
            microPointerStyle = MicroPointerStyle.valueOf(
                values[offset + AXIS_DESIGN_FIELDS] as String
            ),
            microPointerSavedShape = Shape.entries.firstOrNull {
                it.name == values[offset + AXIS_DESIGN_FIELDS + 1]
            },
            microPointerSize = values[offset + AXIS_DESIGN_FIELDS + 2] as Float,
            expertRecipe = decodeRecipe(
                values,
                offset + RECIPE_FREE_DESIGN_FIELDS,
                (values[offset + IMAGE_ID_FIELD] as String).ifEmpty { null }
            )
        ).validated()

        private fun decodeMiniAxis(value: Any): Float? {
            val axis = value as Float
            if (axis == UNSET_OPTIONAL_VALUE) return null
            require(axis in 0f..1f)
            return axis
        }

        private fun encodeMiniAxis(value: Float?): Float =
            value?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: UNSET_OPTIONAL_VALUE

        private fun upgradeLegacySnapshot(values: List<Any>, fields: Int): List<Any>? {
            val oldProfiles = 1 + 3 * fields
            val oldBase = oldProfiles + 4
            if (values.size !in setOf(oldBase, oldBase + fields)) return null
            val axisDefaults = if (fields == LEGACY_DESIGN_FIELDS) {
                listOf(
                    false,
                    UNSET_OPTIONAL_VALUE,
                    UNSET_OPTIONAL_VALUE,
                    PointerLimits.DEFAULT_DISPLAY_SCALE,
                    UNSET_OPTIONAL_VALUE
                )
            } else {
                emptyList()
            }
            val defaultRenderingFields = if (fields < RECIPE_FREE_DESIGN_FIELDS) {
                axisDefaults + listOf(MicroPointerStyle.Arrow.name, "", DEFAULT_MICRO_POINTER_SIZE)
            } else {
                emptyList()
            }
            val newFields = defaultRenderingFields + encodeRecipe(null)
            return buildList {
                add(SCHEMA_VERSION)
                values.subList(1, oldProfiles).chunked(fields).forEach { designFields ->
                    addAll(designFields)
                    addAll(newFields)
                }
                addAll(values.subList(oldProfiles, oldBase))
                if (values.size > oldBase) {
                    addAll(values.subList(oldBase, values.size))
                    addAll(newFields)
                }
            }
        }

        fun saver(persisted: StudioState, imageExists: (String) -> Boolean) =
            listSaver<StudioEditorState, Any>(
                save = { editor ->
                    listOf(SCHEMA_VERSION) +
                        encode(editor.homeDraft.value) +
                        encode(editor.draft.value) +
                        encode(editor.savedDraft.value) +
                        listOf(
                            editor.homeProfileId.value.orEmpty(),
                            editor.activeProfileId.value.orEmpty(),
                            editor.homeLocalAuthoring.value,
                            editor.localAuthoring
                        ) +
                        // Keep the persisted library revision independent of the editor's clean baseline.
                        persisted.saved.firstOrNull { it.id == editor.activeProfileId.value }
                            ?.design?.let(::encode).orEmpty()
                },
                restore = { values ->
                    restoreSnapshot(values, persisted, imageExists)
                }
            )

        private fun normalizeSnapshot(snapshot: List<Any>): List<Any>? =
            when (snapshot.firstOrNull()) {
                SCHEMA_VERSION -> snapshot
                RECIPE_FREE_SCHEMA_VERSION -> upgradeLegacySnapshot(
                    snapshot,
                    RECIPE_FREE_DESIGN_FIELDS
                )
                AXIS_SCHEMA_VERSION -> upgradeLegacySnapshot(snapshot, AXIS_DESIGN_FIELDS)
                LEGACY_SCHEMA_VERSION -> upgradeLegacySnapshot(snapshot, LEGACY_DESIGN_FIELDS)
                else -> null
            }

        // Older snapshots omitted recipe provenance. Recover only an exact canonical local
        // design match, never infer provenance from an image ID or a title.
        private fun restoreRecipe(
            design: PointerDesign,
            canonical: List<PointerDesign>,
            legacy: Boolean
        ): PointerDesign {
            if (!legacy) return design
            val matches = canonical.filter {
                it.copy(expertRecipe = null) == design
            }.distinct()
            return matches.singleOrNull() ?: design
        }

        private fun requireImagesExist(
            designs: List<PointerDesign>,
            imageExists: (String) -> Boolean
        ) {
            require(
                designs.all { design ->
                    design.imageId?.let {
                        it.length <= MAX_ID_LENGTH && imageExists(it)
                    } != false
                }
            )
        }

        private fun restoreSnapshot(
            snapshot: List<Any>,
            persisted: StudioState,
            imageExists: (String) -> Boolean
        ): StudioEditorState? {
            // Unknown/corrupt snapshots fall back to persisted Home.
            val values = normalizeSnapshot(snapshot) ?: return null
            return if (values.size !in setOf(BASE_FIELDS, BASE_FIELDS + DESIGN_FIELDS)) {
                null
            } else {
                runCatching {
                    val legacy = snapshot.firstOrNull() != SCHEMA_VERSION
                    val decodedHome = decode(values, 1)
                    val decodedCandidate = decode(values, 1 + DESIGN_FIELDS)
                    val decodedSaved = decode(values, 1 + 2 * DESIGN_FIELDS)
                    val homeId = (values[1 + 3 * DESIGN_FIELDS] as String).ifEmpty { null }
                    val activeId = (values[2 + 3 * DESIGN_FIELDS] as String).ifEmpty {
                        null
                    }
                    // Persisted data wins if a save, apply or reset completed
                    // after the saved-state snapshot. Never resurrect deleted images.
                    require(homeId == persisted.activeProfileId)
                    val persistedHome = if (legacy) {
                        persisted.draft.copy(expertRecipe = null)
                    } else {
                        persisted.draft
                    }
                    require(decodedHome == persistedHome)
                    val home = if (legacy) persisted.draft else decodedHome
                    require(
                        listOfNotNull(homeId, activeId).all {
                            it.length <= MAX_ID_LENGTH
                        }
                    )
                    val currentProfile = persisted.saved.firstOrNull { it.id == activeId }
                    if (activeId == null) {
                        require(values.size == BASE_FIELDS)
                    } else {
                        require(
                            currentProfile != null &&
                                values.size == BASE_FIELDS + DESIGN_FIELDS
                        )
                        val profileDesign = if (legacy) {
                            currentProfile.design.copy(expertRecipe = null)
                        } else {
                            currentProfile.design
                        }
                        require(profileDesign == decode(values, BASE_FIELDS))
                    }
                    val canonical = listOfNotNull(home, currentProfile?.design)
                    val candidate = restoreRecipe(decodedCandidate, canonical, legacy)
                    val saved = restoreRecipe(decodedSaved, canonical, legacy)
                    requireImagesExist(listOf(home, candidate, saved), imageExists)
                    StudioEditorState(
                        StudioState(draft = home, activeProfileId = homeId)
                    ).apply {
                        draft.value = candidate
                        savedDraft.value = saved
                        activeProfileId.value = activeId
                        homeLocalAuthoring.value = values[HOME_AUTHORING_FIELD] as Boolean
                        localAuthoring = values[DRAFT_AUTHORING_FIELD] as Boolean
                    }
                }.getOrNull()
            }
        }
    }
}
