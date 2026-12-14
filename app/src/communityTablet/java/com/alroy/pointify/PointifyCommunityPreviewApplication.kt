package com.alroy.pointify

import android.app.Application
import com.alroy.pointify.community.firebase.FirebaseSparkApplicationErasure
import com.alroy.pointify.community.firebase.NativeSparkErasureWorkerOwner
import com.alroy.pointify.community.firebase.NativeSparkWorkOutcome

/** Only the CommunityTablet Preview manifest installs this worker application. */
class PointifyCommunityPreviewApplication :
    Application(),
    NativeSparkErasureWorkerOwner {
    internal val nativeSparkErasure: FirebaseSparkApplicationErasure? by lazy {
        val preview = loadPreviewCommunityConfig(this) ?: return@lazy null
        FirebaseSparkApplicationErasure(this, preview.firebase)
    }

    override suspend fun processAcceptedSparkErasure(receipt: String): NativeSparkWorkOutcome =
        nativeSparkErasure?.process(receipt) ?: NativeSparkWorkOutcome.MoreWorkOrUnresolved
}
