package com.alroy.pointify.nanosandbox

enum class Availability { READY, DOWNLOADABLE, DOWNLOADING, UNAVAILABLE }

/** The SDK boundary; no Android UI, persistence or native pointer operations. */
interface NanoProvider : AutoCloseable {
    suspend fun availability(): Availability
    suspend fun modelName(): String
    suspend fun download(onProgress: (Long) -> Unit)
    suspend fun generate(prompt: String): String?
}
