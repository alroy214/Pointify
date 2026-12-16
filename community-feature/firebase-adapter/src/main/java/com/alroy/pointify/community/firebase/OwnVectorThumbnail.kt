package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer

/** Only use validated vectors contained in the already-authorized owner document. */
internal fun ownVectorThumbnail(
    readHasImage: () -> Boolean?,
    readVector: () -> CommunityPointer,
): CommunityPointer? = runCatching {
    if (readHasImage() == false) readVector() else null
}.getOrNull()
