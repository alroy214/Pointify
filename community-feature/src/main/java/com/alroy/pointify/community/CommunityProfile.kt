package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

val communityAvatarDoodles = listOf(
    "cursor", "mouse", "cat", "ghost", "robot", "rocket", "gamepad", "star",
    "rabbit", "fish", "smile", "alien", "octopus", "fox", "panda", "unicorn",
    "butterfly", "moon", "rainbow", "palette", "diamond", "clover", "mouse_friend", "frog",
)
// Keep this vocabulary and pattern identical to the Preview Firestore rules.
private val handleAdjectives = listOf("cosmic", "lunar", "swift", "amber", "mint", "nova", "quiet", "solar", "pixel", "misty", "coral", "cloud", "glow", "silver", "frost", "velvet")
private val handleNouns = listOf("otter", "fox", "owl", "panda", "gecko", "moth", "comet", "mouse", "finch", "robot", "quokka", "koala", "rabbit", "whale", "lynx", "frog")
private val handlePattern = Regex("(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}")
private val handleRandom = java.security.SecureRandom()

fun validHandle(value: String): Boolean = handlePattern.matches(value)

fun generateCommunityHandle(): String =
    handleAdjectives[handleRandom.nextInt(handleAdjectives.size)] + "_" +
        handleNouns[handleRandom.nextInt(handleNouns.size)] + "_" +
        handleRandom.nextInt(10_000).toString().padStart(4, '0')

/** Only a server-validated slot is used for the public design label. */
fun publicDesignTitle(slot: Int): String {
    require(slot in 1..10)
    return "Pointer $slot"
}

/** Never fall back to a real name, email, or UID for public attribution. */
fun publicHandle(handle: String?): String = handle?.takeIf(::validHandle)?.let { "@$it" }.orEmpty()

/** Readable presentation of public data only; the stable handle stays unchanged for links. */
fun publicCreatorDescription(publicName: String?): String {
    val label = publicName.orEmpty().trim()
    val handle = label.removePrefix("@")
    if (validHandle(handle)) {
        return handle.split('_').take(2).joinToString(" ") { word ->
            word.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
        }
    }
    return label.takeUnless { it.startsWith('@') }.orEmpty()
}

const val AVATAR_BACKGROUND_COUNT = 8

data class CommunityAvatar(
    val doodle: Int = 0,
    val pointer: CommunityPointer? = null,
    val backgroundIndex: Int? = null,
    val publicExpert: PublicExpertAvatarImage? = null,
) {
    init {
        require(doodle in communityAvatarDoodles.indices)
        require(backgroundIndex == null || backgroundIndex in 0 until AVATAR_BACKGROUND_COUNT)
    }

    val effectiveBackgroundIndex: Int
        get() = backgroundIndex ?: doodle % AVATAR_BACKGROUND_COUNT
}

data class ProfileDraft(
    val name: String = "",
    val handle: String = "",
    val avatar: CommunityAvatar = CommunityAvatar(),
)

interface CommunityProfileRepository {
    suspend fun loadMyProfile(): ProfileDraft
    suspend fun saveMyProfile(profile: ProfileDraft): ProfileDraft
    val supportsPublicExpertAvatar: Boolean get() = false
    suspend fun loadExpertAvatarPage(cursor: CatalogCursor?): CatalogPage = CatalogPage(emptyList(), null)
    suspend fun reviewExpertAvatar(design: GalleryDesign): PublicExpertAvatarReview =
        error("Public Expert avatars unavailable")
    suspend fun updateExpertAvatar(review: PublicExpertAvatarReview?) {
        error("Public Expert avatars unavailable")
    }
}

data class CommunityProfileUi(
    val draft: ProfileDraft = ProfileDraft(),
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val sources: List<LocalPublicationSource>? = null,
    val saved: ProfileDraft? = null,
    val editing: Boolean = false,
    val localAvatar: LocalExpertAvatar? = null,
    val savedLocalAvatar: LocalExpertAvatar? = null,
    val expertSources: List<GalleryDesign> = emptyList(),
    val expertCursor: CatalogCursor? = null,
    val reviewedExpert: PublicExpertAvatarReview? = null,
    val publicAvatarChanged: Boolean = false,
)

class CommunityProfileController(
    private val repository: CommunityProfileRepository,
    private val studio: CommunityStudioBridge,
    @Suppress("UNUSED_PARAMETER") localAvatars: LocalExpertAvatarStore? = null,
) : ViewModel() {
    private val mutable = MutableStateFlow(CommunityProfileUi())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var closed = false

    private fun action(block: suspend () -> Unit) {
        if (closed || mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, failed = false)
        job = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (!closed) mutable.value = mutable.value.copy(failed = true)
            } finally {
                if (!closed) mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun loadLocalAvatarPreview() = load()

    fun load() {
        if (mutable.value.loaded) return
        action {
            val profile = repository.loadMyProfile()
            if (!closed) mutable.value = mutable.value.copy(draft = profile, loaded = true, saved = profile)
        }
    }

    fun beginEdit() {
        if (!closed && mutable.value.loaded && !mutable.value.busy) {
            mutable.value = mutable.value.copy(editing = true, failed = false)
        }
    }

    fun cancelEdit() {
        val current = mutable.value
        if (!closed && !current.busy) {
            mutable.value = current.copy(draft = current.saved ?: ProfileDraft(),
                editing = false, failed = false, sources = null, expertSources = emptyList(),
                expertCursor = null, reviewedExpert = null, publicAvatarChanged = false)
        }
    }

    fun edit(profile: ProfileDraft) {
        if (!closed && mutable.value.loaded && !mutable.value.busy) {
            mutable.value = mutable.value.copy(draft = profile)
        }
    }

    fun chooseStandardAvatar(avatar: CommunityAvatar) {
        if (!closed && mutable.value.loaded && !mutable.value.busy) {
            val current = mutable.value
            mutable.value = current.copy(draft = current.draft.copy(avatar = avatar),
                reviewedExpert = current.reviewedExpert.takeIf { avatar.publicExpert != null },
                publicAvatarChanged = current.publicAvatarChanged || avatar.publicExpert == null)
        }
    }

    fun rerollHandle() {
        if (closed || mutable.value.busy || !mutable.value.editing) return
        val previous = mutable.value.draft.handle
        var handle = generateCommunityHandle()
        while (handle == previous) handle = generateCommunityHandle()
        mutable.value = mutable.value.copy(draft = mutable.value.draft.copy(name = handle, handle = handle))
    }

    fun save() {
        val state = mutable.value
        val profile = state.draft
        if (!validHandle(profile.handle)) return
        action {
            val saved = repository.saveMyProfile(profile.copy(name = profile.handle))
            if (state.publicAvatarChanged && repository.supportsPublicExpertAvatar) {
                // The profile write already committed. If selection fails, retry only the
                // explicit pending selection; Cancel must restore the actual saved handle.
                if (!closed) mutable.value = mutable.value.copy(
                    saved = saved.copy(avatar = saved.avatar.copy(publicExpert = state.saved?.avatar?.publicExpert)),
                )
                repository.updateExpertAvatar(state.reviewedExpert)
            }
            if (!closed) mutable.value = mutable.value.copy(
                draft = saved,
                saved = saved,
                editing = false,
                reviewedExpert = null,
                publicAvatarChanged = false,
                expertSources = emptyList(),
                expertCursor = null,
            )
        }
    }

    fun choosePointer() = action {
        val sources = studio.listAvatarSources().filter { it.expertReview == null }
        if (!closed) mutable.value = mutable.value.copy(sources = sources, expertSources = emptyList(), expertCursor = null)
        if (repository.supportsPublicExpertAvatar) appendExpertPage(null)
    }

    private suspend fun appendExpertPage(cursor: CatalogCursor?) {
        val page = repository.loadExpertAvatarPage(cursor)
        if (closed) return
        val current = mutable.value
        mutable.value = current.copy(
            expertSources = (current.expertSources + page.designs.filter { it.expertMime == "image/png" && !it.hasImage })
                .distinctBy { it.id },
            expertCursor = page.next,
        )
    }

    fun moreExpertAvatars() {
        val cursor = mutable.value.expertCursor ?: return
        action { appendExpertPage(cursor) }
    }

    fun pickExpertAvatar(id: String) {
        val candidate = mutable.value.expertSources.singleOrNull { it.id == id } ?: return
        action {
            val reviewed = repository.reviewExpertAvatar(candidate)
            if (closed) return@action
            val current = mutable.value
            mutable.value = current.copy(
                draft = current.draft.copy(avatar = current.draft.avatar.copy(publicExpert = reviewed.image)),
                reviewedExpert = reviewed,
                publicAvatarChanged = true,
                sources = null,
                expertSources = emptyList(),
                expertCursor = null,
            )
        }
    }

    fun pickPointer(id: String) {
        val source = mutable.value.sources?.singleOrNull { it.id == id } ?: return
        if (source.expertReview != null) return
        action {
            val design = studio.resolveAvatarSource(id)
            require(!design.hasCustomImage && design.expertMedia == null) {
                "Only vector designs can be profile avatars"
            }
            if (closed) return@action
            val current = mutable.value
            mutable.value = current.copy(
                draft = current.draft.copy(avatar = current.draft.avatar.copy(pointer = design.pointer, publicExpert = null)),
                sources = null,
                reviewedExpert = null,
                publicAvatarChanged = true,
                expertSources = emptyList(),
                expertCursor = null,
            )
        }
    }

    fun closePicker() {
        if (!closed && !mutable.value.busy) mutable.value = mutable.value.copy(sources = null, expertSources = emptyList(), expertCursor = null)
    }

    fun close() {
        closed = true
        job?.cancel()
        mutable.value = CommunityProfileUi()
    }
}
