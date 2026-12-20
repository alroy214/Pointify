package com.alroy.pointify

internal object PublicCreatorLink {
    private const val URL_PREFIX = "https://alroy214.github.io/pointify-creator/?creator="
    private const val LEGACY_URL_PREFIX =
        "https://pointify-expert-preview.vercel.app/community/creator/"
    private const val GITHUB_FILES_PREFIX =
        "https://github.com/alroy214/Pointify/tree/main/docs/community-creator-previews/"
    private const val FIRESTORE_DOCUMENT =
        "projects/pointify-community-preview/databases/(default)/documents/publicCreatorProfiles/"
    private val aliasFormat = Regex("[a-f0-9]{32}")

    fun alias(value: String?): String? {
        val candidate = when {
            value?.startsWith(URL_PREFIX) == true -> value.removePrefix(URL_PREFIX)
            value?.startsWith(LEGACY_URL_PREFIX) == true -> value.removePrefix(LEGACY_URL_PREFIX)
            else -> null
        }
        return candidate?.takeIf(aliasFormat::matches)
    }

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
