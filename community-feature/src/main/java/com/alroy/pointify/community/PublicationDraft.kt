package com.alroy.pointify.community

// An opaque local design identity; the studio adapter must resolve and validate
// the current portable design before transferring any bytes.
data class LocalPublicationSource(
    val id: String,
    val title: String,
    val expertReview: CommunityExpertMedia? = null,
    val avatarPointer: CommunityPointer? = null
)

data class PublicationDraft(
    val source: LocalPublicationSource? = null,
    val title: String = "",
    val description: String = "",
    val category: CommunityCategory = CommunityCategory.OTHER,
    val confirmedPublic: Boolean = false,
)

data class PublicationRequest(
    val sourceId: String,
    val title: String,
    val description: String,
    val category: CommunityCategory,
)

private const val MAX_TITLE_LENGTH = 40
private const val MAX_DESCRIPTION_LENGTH = 280

fun publicationRequest(draft: PublicationDraft): PublicationRequest? {
    val source = draft.source ?: return null
    val title = draft.title.trim()
    if (!draft.confirmedPublic || source.id.isBlank() || title.isEmpty() ||
        title.length > MAX_TITLE_LENGTH || draft.description.length > MAX_DESCRIPTION_LENGTH ||
        title.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) {
        return null
    }
    return PublicationRequest(source.id, title, draft.description, draft.category)
}
