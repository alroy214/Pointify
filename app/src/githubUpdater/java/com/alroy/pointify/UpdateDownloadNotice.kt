package com.alroy.pointify

/** One foreground request can offer consent only while an actual transfer is running. */
internal class UpdateDownloadNotice(private val offer: () -> Unit) {
    private var attempt: Any? = null
    private var armed = false

    fun begin(): Any = Any().also {
        attempt = it
        armed = false
    }

    fun accepted(request: Any) {
        if (request === attempt) armed = true
    }

    fun observe(stage: UpdateTransfer) {
        when (stage) {
            UpdateTransfer.RUNNING -> if (armed) {
                cancel()
                offer()
            }
            UpdateTransfer.READY, UpdateTransfer.FAILED -> cancel()
            UpdateTransfer.IDLE -> if (armed) cancel()
            UpdateTransfer.WAITING, UpdateTransfer.PAUSED -> Unit
        }
    }

    fun cancel() {
        attempt = null
        armed = false
    }
}
