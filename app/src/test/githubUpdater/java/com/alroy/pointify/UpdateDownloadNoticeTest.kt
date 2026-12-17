package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateDownloadNoticeTest {
    @Test
    fun offersOnceOnlyAfterAUserRequestedTransferRuns() {
        var offers = 0
        val notice = UpdateDownloadNotice { offers++ }
        notice.observe(UpdateTransfer.RUNNING)
        val attempt = notice.begin()
        notice.observe(UpdateTransfer.RUNNING)
        notice.accepted(attempt)
        notice.observe(UpdateTransfer.WAITING)
        notice.observe(UpdateTransfer.PAUSED)
        assertEquals(0, offers)
        notice.observe(UpdateTransfer.RUNNING)
        notice.observe(UpdateTransfer.RUNNING)
        assertEquals(1, offers)
    }

    @Test
    fun completionFailureAndPauseCannotProduceALaterPrompt() {
        var offers = 0
        val notice = UpdateDownloadNotice { offers++ }
        for (terminal in listOf(UpdateTransfer.IDLE, UpdateTransfer.READY, UpdateTransfer.FAILED)) {
            notice.accepted(notice.begin())
            notice.observe(terminal)
            notice.observe(UpdateTransfer.RUNNING)
        }
        val stale = notice.begin()
        notice.cancel()
        notice.accepted(stale)
        notice.observe(UpdateTransfer.RUNNING)
        assertEquals(0, offers)
    }
}
