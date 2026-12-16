package com.alroy.pointify.community

private const val MAX_COMMENT_LENGTH = 500
private const val MAX_PROFILE_NAME_LENGTH = 40
private const val MAX_PROFILE_BIO_LENGTH = 160

data class CreatorProfile(val id: String, val displayName: String, val bio: String,
    val handle: String? = null, val avatar: CommunityAvatar = CommunityAvatar())

data class CommunityComment(val authorId: String, val authorName: String, val text: String)

data class DesignSocialState(
    val designId: String,
    val creatorId: String,
    val viewerId: String?,
    val rating: Int,
    val starred: Boolean,
    val comments: List<CommunityComment> = emptyList(),
    val submitting: Boolean = false,
    val reaction: String? = null,
    val reactionCounts: Map<String, Int> = emptyMap(),
    val reactionsAvailable: Boolean = false,
) {
    init {
        require(rating >= 0)
        require(reaction == null || validCommunityReaction(reaction))
        require(reactionCounts.all { (emoji, count) -> validCommunityReaction(emoji) && count > 0 })
    }

    val canStar: Boolean
        get() = viewerId != null && !submitting

    val canReact: Boolean
        get() = reactionsAvailable && viewerId != null && !submitting

    val canComment: Boolean
        get() = viewerId != null && !submitting
}

fun visibleComments(state: DesignSocialState, ignoredCreators: Set<String>): List<CommunityComment> =
    state.comments.filterNot { it.authorId in ignoredCreators }

fun validComment(text: String): String? =
    text.trim().takeIf { it.isNotEmpty() && it.length <= MAX_COMMENT_LENGTH }

fun validCreatorProfile(profile: CreatorProfile): Boolean =
    profile.id.isNotBlank() && profile.displayName.isNotBlank() &&
        profile.displayName.length <= MAX_PROFILE_NAME_LENGTH &&
        profile.bio.length <= MAX_PROFILE_BIO_LENGTH

// The adapter derives the acting identity from its authenticated session.
// Setting desired star state is idempotent; never expose a client-set rating.
interface CommunitySocialRepository {
    suspend fun loadSocial(designId: String): DesignSocialState
    suspend fun loadStar(designId: String): DesignSocialState = loadSocial(designId)
    suspend fun setStar(designId: String, starred: Boolean): DesignSocialState
    suspend fun setReaction(designId: String, emoji: String?): DesignSocialState =
        error("Reactions unavailable")
    suspend fun saveComment(designId: String, text: String): DesignSocialState
    suspend fun deleteOwnComment(designId: String): DesignSocialState
    suspend fun loadCreator(creatorId: String): CreatorProfile?
    suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean)
}
