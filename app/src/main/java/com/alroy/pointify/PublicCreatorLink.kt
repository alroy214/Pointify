package com.alroy.pointify

internal object PublicCreatorLink {
    private const val URL_PREFIX = "https://alroy214.github.io/pointify-creator/?creator="
    private const val GITHUB_FILES_PREFIX =
        "https://github.com/alroy214/Pointify/tree/main/docs/community-creator-previews/"
    private const val FIRESTORE_DOCUMENT =
        "projects/pointify-community-preview/databases/(default)/documents/publicCreatorProfiles/"
    private val aliasFormat = Regex("[a-f0-9]{32}")

    fun alias(value: String?): String? =
        value?.takeIf { it.startsWith(URL_PREFIX) }?.removePrefix(URL_PREFIX)
            ?.takeIf(aliasFormat::matches)

    fun publicDocument(alias: String): String {
        require(aliasFormat.matches(alias))
        return FIRESTORE_DOCUMENT + alias
    }

    fun publicItem(alias: String, item: String): String {
        require(validOpaqueId(item))
        return publicDocument(alias) + "/items/" + item
    }

    fun validOpaqueId(value: String): Boolean = aliasFormat.matches(value)

    fun firestoreUrl(document: String): String = "https://firestore.googleapis.com/v1/$document"

    fun url(alias: String): String {
        require(validOpaqueId(alias))
        return URL_PREFIX + alias
    }

    fun githubFilesUrl(alias: String): String {
        require(validOpaqueId(alias))
        return GITHUB_FILES_PREFIX + alias
    }
}
