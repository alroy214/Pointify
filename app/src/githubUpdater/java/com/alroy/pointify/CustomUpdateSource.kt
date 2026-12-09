package com.alroy.pointify

import java.net.URI
import java.net.URISyntaxException

internal object CustomUpdateSource {
    private const val MAX_URL_LENGTH = 2048

    fun validate(value: String): String? {
        val input = value.trim()
        val uri = input.takeIf { it.length <= MAX_URL_LENGTH }?.let(::parseUri) ?: return null
        return input.takeIf {
            uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
                uri.rawFragment == null && uri.rawQuery == null
        }
    }

    private fun parseUri(value: String): URI? = try {
        URI(value)
    } catch (_: URISyntaxException) {
        null
    }
}
