package com.alroy.pointify

import android.app.Activity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallerResultTest {
    @Test
    fun discardsOnlyTheMatchingSuccessfullyInstalledDownload() {
        val active = "current"
        assertTrue(UpdateInstaller.shouldDiscard(Activity.RESULT_OK, active, active))
        assertFalse(UpdateInstaller.shouldDiscard(Activity.RESULT_OK, "old", active))
        assertFalse(UpdateInstaller.shouldDiscard(Activity.RESULT_OK, null, active))
    }

    @Test
    fun keepsTheVerifiedDownloadForRetryAfterCancellationOrFailure() {
        val active = "current"
        assertFalse(UpdateInstaller.shouldDiscard(Activity.RESULT_CANCELED, active, active))
        assertFalse(UpdateInstaller.shouldDiscard(Activity.RESULT_FIRST_USER, active, active))
    }
}
