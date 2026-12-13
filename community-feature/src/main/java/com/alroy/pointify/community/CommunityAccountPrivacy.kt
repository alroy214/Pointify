package com.alroy.pointify.community

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class CommunityVisibilityReview(val hidden: Boolean, val revision: String)

/** Null visibility and Unavailable deletion mean that no capable trusted provider is mounted. */
data class CommunityAccountPrivacyState(
    val visibility: CommunityVisibilityReview? = null,
    val erasure: CommunityErasureState = CommunityErasureState.Unavailable,
)

enum class CommunityErasureState { Unavailable, Ready, Received }

/** A one-use in-memory authorization bound by the adapter to the same account and fresh auth. */
fun interface CommunityErasureConsent {
    suspend fun requestDeletion(): Boolean
}

/**
 * Optional, trusted Preview session capability, never constructed from UI/user-selected IDs.
 * An adapter must bind every action to the current verified owner (including after suspension),
 * use the server revision for visibility, and report Received only from a trusted receipt.
 * A true deletion response acknowledges receipt, not that account or data were deleted.
 */
interface CommunityAccountPrivacyGateway {
    val state: StateFlow<CommunityAccountPrivacyState>

    suspend fun setCommunityHidden(expected: CommunityVisibilityReview, hidden: Boolean): Boolean

    /** Performs provider re-authentication and returns an opaque consent action; no deletion here. */
    suspend fun reauthenticateForDeletion(): CommunityErasureConsent?
}

private sealed interface PrivacyReview {
    data class Visibility(val expected: CommunityVisibilityReview) : PrivacyReview
    data object Reauthenticate : PrivacyReview
    data class Delete(val consent: CommunityErasureConsent) : PrivacyReview
}

@Composable
internal fun CommunityAccountPrivacyPanel(gateway: CommunityAccountPrivacyGateway) {
    val state by gateway.state.collectAsState()
    var review by remember(gateway) { mutableStateOf<PrivacyReview?>(null) }
    var running by remember(gateway) { mutableStateOf(false) }
    var failed by remember(gateway) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val begin: (PrivacyReview) -> Unit = {
        failed = false
        review = it
    }
    Column {
        state.visibility?.let { current ->
            val action = if (current.hidden) R.string.account_privacy_restore else R.string.account_privacy_hide
            OutlinedButton(
                onClick = { begin(PrivacyReview.Visibility(current)) },
                enabled = !running && state.erasure != CommunityErasureState.Received,
                modifier = Modifier.testTag("account-privacy-visibility"),
            ) { Text(stringResource(action)) }
        }
        when (state.erasure) {
            CommunityErasureState.Unavailable -> Unit
            CommunityErasureState.Ready -> TextButton(
                onClick = { begin(PrivacyReview.Reauthenticate) },
                enabled = !running,
                modifier = Modifier.testTag("account-privacy-delete"),
            ) { Text(stringResource(R.string.account_privacy_delete), color = MaterialTheme.colorScheme.error) }
            CommunityErasureState.Received -> Text(
                stringResource(R.string.account_privacy_received),
                modifier = Modifier.testTag("account-privacy-pending"),
            )
        }
        if (failed) Text(stringResource(R.string.account_privacy_failure))
    }
    review?.let { step ->
        PrivacyConsentDialog(
            step = step,
            enabled = !running && step.isCurrent(gateway.state.value),
            busy = running,
            dismiss = { review = null },
            proceed = {
                if (!running && step.isCurrent(gateway.state.value)) {
                    running = true
                    scope.launch {
                        try {
                            val result = submitPrivacyStep(gateway, step)
                            review = result.first
                            failed = !result.second
                        } finally {
                            running = false
                        }
                    }
                }
            },
        )
    }
}

private fun PrivacyReview.isCurrent(state: CommunityAccountPrivacyState): Boolean =
    when (this) {
        is PrivacyReview.Visibility -> state.visibility == expected && state.erasure != CommunityErasureState.Received
        PrivacyReview.Reauthenticate, is PrivacyReview.Delete -> state.erasure == CommunityErasureState.Ready
    }

private suspend fun submitPrivacyStep(
    gateway: CommunityAccountPrivacyGateway,
    step: PrivacyReview
): Pair<PrivacyReview?, Boolean> = try {
    when (step) {
        is PrivacyReview.Visibility -> null to gateway.setCommunityHidden(step.expected, !step.expected.hidden)
        PrivacyReview.Reauthenticate -> {
            val proof = gateway.reauthenticateForDeletion()
            proof?.let { PrivacyReview.Delete(it) } to (proof != null)
        }
        is PrivacyReview.Delete -> null to step.consent.requestDeletion()
    }
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null to false
}

@Composable
private fun PrivacyConsentDialog(
    step: PrivacyReview,
    enabled: Boolean,
    busy: Boolean,
    dismiss: () -> Unit,
    proceed: () -> Unit,
) {
    val title = when (step) {
        is PrivacyReview.Visibility ->
            if (step.expected.hidden) R.string.account_privacy_restore else R.string.account_privacy_hide
        else -> R.string.account_privacy_delete
    }
    val body = when (step) {
        is PrivacyReview.Visibility ->
            if (step.expected.hidden) R.string.account_privacy_restore_body else R.string.account_privacy_hide_body
        PrivacyReview.Reauthenticate -> R.string.account_privacy_reauth_body
        is PrivacyReview.Delete -> R.string.account_privacy_delete_body
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        confirmButton = {
            TextButton(
                onClick = proceed,
                enabled = enabled,
                modifier = Modifier.testTag(
                    when (step) {
                        PrivacyReview.Reauthenticate -> "account-privacy-reauth"
                        is PrivacyReview.Delete -> "account-privacy-delete-confirm"
                        is PrivacyReview.Visibility -> "account-privacy-visibility-confirm"
                    },
                ),
            ) {
                Text(stringResource(if (step == PrivacyReview.Reauthenticate) R.string.account_privacy_reauth else title))
            }
        },
        dismissButton = {
            TextButton(
                onClick = dismiss,
                enabled = !busy,
                modifier = Modifier.testTag("account-privacy-cancel"),
            ) { Text(stringResource(R.string.community_cancel)) }
        },
    )
}
