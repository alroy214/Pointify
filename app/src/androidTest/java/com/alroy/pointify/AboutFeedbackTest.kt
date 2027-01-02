package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutFeedbackTest {
    @Test
    fun feedbackIsAvailableOnlyInGitHubDistribution() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val versionName = requireNotNull(
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        )
        val isOtherDistribution = versionName.endsWith("-gx") ||
            versionName.endsWith("-expertlab") || versionName.endsWith("-spritelab")
        assertEquals(
            !isOtherDistribution,
            context.resources.getBoolean(R.bool.pointify_github_distribution)
        )
        assertFalse(context.getString(R.string.about_github_feedback).isBlank())
    }

    @Test
    fun feedbackUrlOpensNewIssueWithoutPrefilledInformation() {
        val url = URI(POINTIFY_GITHUB_NEW_ISSUE_URL)
        assertEquals("https", url.scheme)
        assertEquals("github.com", url.host)
        assertEquals("/alroy214/Pointify/issues/new/choose", url.path)
        assertNull(url.query)
        assertNull(url.fragment)
        assertNull(url.userInfo)
    }
}
