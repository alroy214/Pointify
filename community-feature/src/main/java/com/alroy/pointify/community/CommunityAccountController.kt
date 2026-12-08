package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AccountIdentity(val uid: String, val verified: Boolean) {
    init { require(uid.isNotBlank()) }
}

interface CommunityAccountGateway {
    fun currentIdentity(): AccountIdentity?
    suspend fun emailSignIn(email: String, password: String)
    suspend fun googleSignIn()
    suspend fun sendVerification()
    suspend fun refreshVerification()
    suspend fun resetPassword(email: String)
    suspend fun signOut(): Boolean
}

/** Account UI state is not admission. The server rules decide whether gallery access is allowed. */
class CommunityAccountController(
    private val gateway: CommunityAccountGateway,
    private val onIdentityChanged: (AccountIdentity?) -> Unit,
) : ViewModel() {
    private var identity: AccountIdentity? = null
    private var closed = false
    private val mutable = MutableStateFlow(CommunityAccountUi())
    val state = mutable.asStateFlow()

    init { reconcile() }

    private fun AccountIdentity?.status() = when {
        this == null -> CommunityAccountStatus.SIGNED_OUT
        verified -> CommunityAccountStatus.VERIFIED
        else -> CommunityAccountStatus.UNVERIFIED
    }

    private fun reconcile() {
        val next = gateway.currentIdentity()
        if (next != identity) {
            identity = next
            onIdentityChanged(next)
        }
        mutable.value = mutable.value.copy(status = next.status())
    }

    fun syncIdentity() {
        if (!closed && !mutable.value.busy) reconcile()
    }

    private fun action(
        required: CommunityAccountStatus? = null,
        sent: Boolean = false,
        operation: suspend () -> Boolean,
    ) {
        if (closed || mutable.value.busy || (required != null && mutable.value.status != required)) return
        mutable.value = mutable.value.copy(busy = true, failed = false, requestSent = false)
        viewModelScope.launch {
            var ok = false
            try {
                ok = operation()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Do not expose raw provider errors or personal details.
            } finally {
                if (!closed) {
                    reconcile()
                    mutable.value = mutable.value.copy(busy = false, failed = !ok, requestSent = ok && sent)
                }
            }
        }
    }

    /** A disposed host must not reconcile a late provider result or reopen its session. */
    fun close() {
        if (closed) return
        closed = true
        viewModelScope.cancel()
        identity = null
        mutable.value = CommunityAccountUi()
        onIdentityChanged(null)
    }

    fun emailSignIn(email: String, password: String) {
        if (email.isBlank() || password.isEmpty()) return
        action(CommunityAccountStatus.SIGNED_OUT) {
            gateway.emailSignIn(email.trim(), password)
            true
        }
    }
    fun googleSignIn() = action(CommunityAccountStatus.SIGNED_OUT) { gateway.googleSignIn(); true }
    fun resetPassword(email: String) {
        if (email.isBlank()) return
        action(CommunityAccountStatus.SIGNED_OUT, sent = true) { gateway.resetPassword(email.trim()); true }
    }
    fun sendVerification() = action(CommunityAccountStatus.UNVERIFIED, sent = true) { gateway.sendVerification(); true }
    fun refreshVerification() = action(CommunityAccountStatus.UNVERIFIED) { gateway.refreshVerification(); true }
    fun signOut() {
        if (mutable.value.status == CommunityAccountStatus.SIGNED_OUT) return
        action { gateway.signOut() }
    }
}
