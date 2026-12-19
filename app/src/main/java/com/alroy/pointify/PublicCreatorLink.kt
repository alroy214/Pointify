package com.alroy.pointify

internal object PublicCreatorLink {
    private const val URL_PREFIX = "https://pointify-expert-preview.vercel.app/community/creator/"
    private val aliasFormat = Regex("[a-f0-9]{32}")

    fun alias(value: String?): String? =
        value?.takeIf { it.startsWith(URL_PREFIX) }?.removePrefix(URL_PREFIX)
            ?.takeIf(aliasFormat::matches)

    fun url(alias: String): String {
        require(aliasFormat.matches(alias))
        return URL_PREFIX + alias
    }
}
