package com.alroy.pointify.community.firebase

import java.util.concurrent.CancellationException

/** The named leaf must be removed first; the compatibility rule denies legacy proof until then. */
internal suspend fun erasePrivateBackupLeaves(
    expected: SparkPrivateBackupErasure.Fence,
    legacy: SparkPrivateBackupErasure.Port,
    named: SparkPrivateBackupErasure.Port?
): SparkPrivateBackupErasure.Phase {
    val absent = SparkPrivateBackupErasure.Phase.PrivateBackupAbsent
    val leaves = listOfNotNull(named, legacy)
    return if (leaves.all { SparkPrivateBackupErasure(it).run(expected) == absent } &&
        verifyPrivateBackupLeavesAbsent(expected, legacy, named)
    ) {
        absent
    } else {
        SparkPrivateBackupErasure.Phase.ReconcileRequired
    }
}

internal suspend fun verifyPrivateBackupLeavesAbsent(
    expected: SparkPrivateBackupErasure.Fence,
    legacy: SparkPrivateBackupErasure.Port,
    named: SparkPrivateBackupErasure.Port?
): Boolean = try {
    listOfNotNull(named, legacy).all {
        it.readFence() == expected && it.readBackupVersion() == null && it.readFence() == expected
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}
