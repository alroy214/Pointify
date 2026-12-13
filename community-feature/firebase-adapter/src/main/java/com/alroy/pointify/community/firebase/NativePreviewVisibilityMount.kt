package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.PreviewAccountVisibilityGateway
import com.alroy.pointify.community.VerifiedPreviewVisibilityTransport
import com.alroy.pointify.community.VisibilityWireRequest
import com.alroy.pointify.community.VisibilityWireResponse
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Preview asset can opt in to the exact trusted service and hardware-backed provider.
 * It does not authorize an action: the service must independently verify fresh native proof.
 */
class ApprovedNativePreviewVisibility internal constructor(
    internal val issuer: PreviewVisibilityHttpsIssuer,
    internal val attestor: PreviewChallengeAttestor
) {
    companion object {
        internal const val APPROVED_ORIGIN = "https://pointify-expert-preview-backup.onrender.com"

        /** Only the Community Preview composition passes the opt-in immutable asset field. */
        fun forPreviewAsset(origin: String?): ApprovedNativePreviewVisibility? {
            if (origin != APPROVED_ORIGIN) return null
            val approved = URI(APPROVED_ORIGIN)
            return create(true, approved, approved, NativeKeystoreEvidence())
        }

        internal fun create(
            enabled: Boolean = false,
            configuredOrigin: URI,
            exactApprovedOrigin: URI,
            attestor: PreviewChallengeAttestor?
        ): ApprovedNativePreviewVisibility? {
            val provider = attestor ?: return null
            val issuer =
                PreviewVisibilityHttpsIssuer.create(enabled, configuredOrigin, exactApprovedOrigin)
                    ?: return null
            return ApprovedNativePreviewVisibility(issuer, provider)
        }
    }
}

/** Event updates are main-thread confined; the underlying proof lease also guards async results. */
internal class NativePreviewVisibilityMount<T : Any>(
    private val approved: ApprovedNativePreviewVisibility?,
    currentUser: () -> T?,
    readToken: suspend (T) -> String?
) {
    @Volatile private var foreground = false
    private val session = NativePreviewVisibilitySession(
        enabled = approved != null,
        currentVerifiedPreviewUser = { if (foreground) currentUser() else null },
        readIdToken = readToken
    )
    private val mutableGateway = MutableStateFlow<PreviewAccountVisibilityGateway?>(null)
    val gateway = mutableGateway.asStateFlow()
    private var binding: PreviewPrivacyBinding? = null

    fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        if (!value) invalidate() else reconcile()
    }

    fun invalidate() {
        session.invalidate()
        binding = null
        mutableGateway.value = null
    }

    fun reconcile() {
        val service = approved ?: return
        val current = session.currentBinding()
        if (current === binding) return
        binding = current
        if (current == null) {
            mutableGateway.value = null
            return
        }
        val proof =
            PreviewPrivacyProofCall(session::currentBinding, true, service.issuer, service.attestor)
        mutableGateway.value =
            PreviewAccountVisibilityGateway(object : VerifiedPreviewVisibilityTransport {
                override fun isCurrentVerifiedPreviewSession() =
                    session.currentBinding() === current

                override suspend fun exchange(
                    request: VisibilityWireRequest
                ): VisibilityWireResponse =
                    service.issuer.exchangeFinal(request, proof, ::isCurrentVerifiedPreviewSession)
                        ?: VisibilityWireResponse(503, null, "")
            })
    }

    fun close() {
        foreground = false
        session.close()
        binding = null
        mutableGateway.value = null
    }
}
