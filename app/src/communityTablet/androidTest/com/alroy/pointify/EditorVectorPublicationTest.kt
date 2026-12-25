package com.alroy.pointify

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.PublicationStatus
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class EditorVectorPublicationTest {
    private val link = LocalPublicationLink("owner_1", "200:0", "studio:saved:original")
    private val row = OwnPublication(
        "owner_1",
        1,
        "Pointer",
        PublicationStatus.PUBLISHED,
        incarnation = "200:0"
    )

    @Test
    fun previousExactIncarnationDoesNotBecomeUnpublishedAfterEditing() {
        val known = StoredPublicationLink.Known(link)
        assertEquals(
            VectorEditorPublication.Published,
            vectorEditorPublication(known, row, link.revision, true)
        )
        assertEquals(
            VectorEditorPublication.PublishedWithLocalEdits,
            vectorEditorPublication(known, row, "studio:saved:edited", true)
        )
        assertEquals(
            VectorEditorPublication.HiddenWithLocalEdits,
            vectorEditorPublication(
                known,
                row.copy(status = PublicationStatus.HIDDEN),
                link.revision,
                false
            )
        )
    }

    @Test
    fun staleAndAmbiguousTransitionsNeverBecomeNewPublications() {
        val known = StoredPublicationLink.Known(link)
        for (serverRow in listOf(null, row.copy(id = "other_1"), row.copy(incarnation = "201:0"))) {
            assertEquals(
                VectorEditorPublication.NeedsVerification,
                vectorEditorPublication(known, serverRow, link.revision, true)
            )
        }
        assertEquals(
            VectorEditorPublication.NeedsVerification,
            vectorEditorPublication(StoredPublicationLink.Pending, null, link.revision, true)
        )
        assertEquals(
            VectorEditorPublication.NeedsVerification,
            vectorEditorPublication(StoredPublicationLink.Unverifiable, null, link.revision, true)
        )
        assertEquals(
            VectorEditorPublication.NotPublished,
            vectorEditorPublication(StoredPublicationLink.Missing, null, link.revision, true)
        )
    }
}

class EditorCommunityStatusNavigationTest {
    @get:Rule val compose = createComposeRule()

    private class EditorLifecycle : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private class LookupFixture {
        val reads = AtomicInteger()
        val visible = mutableStateOf(true)
        val online = mutableStateOf(true)
        val lifecycle = EditorLifecycle()
        var status: String? = null
        var refresh: () -> Unit = {}
    }

    private fun installLookup(): LookupFixture {
        val fixture = LookupFixture()
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fixture.lifecycle) {
                if (fixture.visible.value) {
                    val (loaded, action) = rememberEditorStatusLookup(
                        "owner",
                        "uid",
                        "marker",
                        fixture.online.value,
                        "unavailable"
                    ) {
                        fixture.reads.incrementAndGet()
                        "verified"
                    }
                    SideEffect {
                        fixture.status = loaded
                        fixture.refresh = action
                    }
                }
            }
        }
        return fixture
    }

    @Test
    fun pauseResumeAndReconnectDoNotReloadOnlyNavigationOrExplicitRefreshDoes() {
        val fixture = installLookup()
        compose.runOnIdle {
            fixture.lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            fixture.lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
            fixture.lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            assertEquals(1, fixture.reads.get())
        }
        repeat(2) {
            compose.runOnIdle {
                fixture.lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                fixture.lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                fixture.lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
                fixture.lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            compose.runOnIdle {
                assertEquals(1, fixture.reads.get())
                assertEquals("verified", fixture.status)
            }
        }
        compose.runOnIdle { fixture.visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { fixture.visible.value = true }
        compose.runOnIdle {
            assertEquals(2, fixture.reads.get())
            fixture.refresh()
        }
        compose.runOnIdle {
            assertEquals(3, fixture.reads.get())
            fixture.online.value = false
        }
        compose.runOnIdle {
            assertEquals("unavailable", fixture.status)
            assertEquals(3, fixture.reads.get())
            fixture.online.value = true
        }
        compose.runOnIdle {
            assertEquals("unavailable", fixture.status)
            assertEquals(3, fixture.reads.get())
            fixture.refresh()
        }
        compose.runOnIdle {
            assertEquals(4, fixture.reads.get())
            assertEquals("verified", fixture.status)
        }
    }

    @Test
    fun identityChangeCancelsPriorReadBeforeShowingNewMarkerStatus() {
        val marker = mutableStateOf("first")
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
        var status: String? = null
        compose.setContent {
            val id = marker.value
            val (loaded, _) = rememberEditorStatusLookup(
                "owner",
                "uid",
                id,
                true,
                "unavailable"
            ) {
                if (id == "first") {
                    started.incrementAndGet()
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.incrementAndGet()
                    }
                } else {
                    "verified-$id"
                }
            }
            SideEffect { status = loaded }
        }
        compose.waitUntil(5_000) { started.get() == 1 }
        compose.runOnIdle { marker.value = "second" }
        compose.waitUntil(5_000) { cancelled.get() == 1 }
        compose.runOnIdle {
            assertEquals("verified-second", status)
            assertEquals(1, started.get())
        }
    }
}
