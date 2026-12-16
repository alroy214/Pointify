package com.alroy.pointify.designer

import com.alroy.pointify.designer.offline.SdTurboCpu
import com.alroy.pointify.designer.offline.U2NetPCursorAlpha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Lab adapter. Mount only in a private build with the audited native dependencies. */
internal class AndroidCpuExpertProbe : ExpertOfflineRuntime {
    override suspend fun diffuseAndMask(description: String, pack: ExpertModelPack): ByteArray? {
        val pixels = SdTurboCpu.generate(pack.diffusion, description, -1) ?: return null
        return withContext(Dispatchers.Default) {
            ensureActive()
            val cutout = U2NetPCursorAlpha.cutoutNativeRgb(pack.alpha, pixels)
            ensureActive()
            cutout
        }
    }
}
