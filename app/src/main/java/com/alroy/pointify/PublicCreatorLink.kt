package com.alroy.pointify

import java.net.URI

internal object PublicCreatorLink {
    const val HOST = "pointify-expert-preview.vercel.app"
    private const val PREFIX = "/community/creator/"
    private val aliasFormat = Regex("[a-f0-9]{32}")

    fun alias(value: String?): String? {
        if (value == null || value.length != "https://".length + HOST.length + PREFIX.length + 32) {
            return null
        }
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.rawAuthority != HOST || uri.rawQuery != null ||
            uri.rawFragment != null || !uri.rawPath.startsWith(PREFIX)
        ) return null
        return uri.rawPath.removePrefix(PREFIX).takeIf(aliasFormat::matches)
    }

    fun url(alias: String): String {
        require(aliasFormat.matches(alias))
        return "https://$HOST$PREFIX$alias"
    }
}
