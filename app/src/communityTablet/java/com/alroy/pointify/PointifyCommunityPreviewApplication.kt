package com.alroy.pointify

import android.app.Application
import androidx.work.Configuration
import com.alroy.pointify.community.firebase.FirebaseSparkApplicationErasure
import com.alroy.pointify.community.firebase.NativeSparkErasureWorkerOwner
import com.alroy.pointify.community.firebase.NativeSparkWorkOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only the CommunityTablet Preview manifest installs this worker application. */
class PointifyCommunityPreviewApplication :
    Application(),
    NativeSparkErasureWorkerOwner,
    Configuration.Provider {
    // WorkManager initializes only when foreground scheduling or a restored job first needs it.
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    internal val nativeSparkErasure: FirebaseSparkApplicationErasure? by lazy {
        val preview = loadPreviewCommunityConfig(this) ?: return@lazy null
        FirebaseSparkApplicationErasure(
            this,
            preview.firebase,
            includeNamedProfiles = preview.namedCursorProfilesEnabled,
            purgeNamedDeviceOutbox = ::purgeNamedDeviceOutbox
        ).apply {
            connectFirestoreDeletion(preview.webClientId, preview.expertPublicationOrigin)
        }
    }

    private suspend fun purgeNamedDeviceOutbox(uid: String, createdAt: Long): Boolean =
        withContext(Dispatchers.IO) {
            NamedCursorOutbox(this@PointifyCommunityPreviewApplication).erase(
                PrivateCursorAccount(uid, createdAt)
            )
        }

    override suspend fun processAcceptedSparkErasure(receipt: String): NativeSparkWorkOutcome =
        nativeSparkErasure?.process(receipt) ?: NativeSparkWorkOutcome.MoreWorkOrUnresolved
}
