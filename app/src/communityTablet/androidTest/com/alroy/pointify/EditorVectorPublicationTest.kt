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

    @Test
    fun pauseResumeAndReconnectDoNotReloadOnlyNavigationOrExplicitRefreshDoes() {
        val reads = AtomicInteger()
        val visible = mutableStateOf(true)
        val online = mutableStateOf(true)
        val lifecycle = EditorLifecycle()
        var status: String? = null
        var refresh: () -> Unit = {}
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) {
                if (visible.value) {
                    val (loaded, action) = rememberEditorStatusLookup(
                        "owner",
                        "uid",
                        "marker",
                        online.value,
                        "unavailable"
                    ) {
                        reads.incrementAndGet()
                        "verified"
                    }
                    SideEffect {
                        status = loaded
                        refresh = action
                    }
                }
            }
        }
        compose.runOnIdle {
            lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            assertEquals(1, reads.get())
        }
        repeat(2) {
            compose.runOnIdle {
                lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
                lifecycle.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            compose.runOnIdle {
                assertEquals(1, reads.get())
                assertEquals("verified", status)
            }
        }
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        compose.runOnIdle {
            assertEquals(2, reads.get())
            refresh()
        }
        compose.runOnIdle {
            assertEquals(3, reads.get())
            online.value = false
        }
        compose.runOnIdle {
            assertEquals("unavailable", status)
            assertEquals(3, reads.get())
            online.value = true
        }
        compose.runOnIdle {
            assertEquals("unavailable", status)
            assertEquals(3, reads.get())
            refresh()
        }
        compose.runOnIdle {
            assertEquals(4, reads.get())
            assertEquals("verified", status)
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
