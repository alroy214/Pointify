package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.AccountIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class VerifiedCommunityBackupIdentity internal constructor(internal val uid: String)

internal class VerifiedCommunityBackupLease {
    private val mutable = MutableStateFlow<VerifiedCommunityBackupIdentity?>(null)
    val identity = mutable.asStateFlow()

    fun reconcile(account: AccountIdentity?) {
        val verifiedUid = account?.takeIf { it.verified }?.uid
        if (verifiedUid != mutable.value?.uid) {
            mutable.value = verifiedUid?.let(::VerifiedCommunityBackupIdentity)
        }
    }

    fun isCurrent(candidate: VerifiedCommunityBackupIdentity, account: AccountIdentity?): Boolean =
        mutable.value === candidate && account?.verified == true && account.uid == candidate.uid
}
