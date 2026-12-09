package com.alroy.pointify

import java.net.URI
import java.net.URISyntaxException

internal object CustomUpdateSource {
    private const val MAX_URL_LENGTH = 2048

    fun validate(value: String): String? {
        val input = value.trim()
        if (input.length > MAX_URL_LENGTH) return null
        val uri = try {
            URI(input)
        } catch (_: URISyntaxException) {
            return null
        }
        return input.takeIf {
            uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
                uri.rawFragment == null && uri.rawQuery == null
        }
    }
}
