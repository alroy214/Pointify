package com.alroy.pointify.community

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface PrivacyReview {
    data class Visibility(val expected: CommunityVisibilityReview) : PrivacyReview
    data object Reauthenticate : PrivacyReview
    data class Delete(val consent: CommunityErasureConsent) : PrivacyReview
}

@Composable
internal fun CommunityAccountPrivacyPanel(gateway: CommunityAccountPrivacyGateway, compact: Boolean = false) {
    val state by gateway.state.collectAsState()
    var review by remember(gateway) { mutableStateOf<PrivacyReview?>(null) }
    var running by remember(gateway) { mutableStateOf(false) }
    var failed by remember(gateway) { mutableStateOf(false) }
    var deletionUnavailable by remember(gateway) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val begin: (PrivacyReview) -> Unit = {
        failed = false
        deletionUnavailable = false
        review = it
    }
    Column {
        if (state.visibility == null && (gateway.canRefreshVisibility || gateway is PreviewAccountVisibilityGateway)) {
            TextButton(
                onClick = {
                    if (!running) {
                        running = true
                        scope.launch {
                            try {
                                failed = !(if (gateway is PreviewAccountVisibilityGateway) gateway.refresh() else gateway.refreshVisibility())
                            } finally {
                                running = false
                            }
                        }
                    }
                },
                enabled = !running,
                modifier = Modifier.testTag("account-privacy-check").accountRowWidth(compact),
            ) { Text(stringResource(R.string.account_privacy_check), Modifier.accountRowWidth(compact)) }
        }
        state.visibility?.let { current ->
            val action = visibilityLabel(current.hidden, gateway.shapeVisibilityOnly)
            val enabled = !running && state.erasure != CommunityErasureState.Received
            val onClick = { begin(PrivacyReview.Visibility(current)) }
            if (compact) {
                AccountActionRow(
                    stringResource(action), onClick, Modifier.testTag("account-privacy-visibility"), enabled,
                )
            } else {
                OutlinedButton(
                    onClick = onClick, enabled = enabled,
                    modifier = Modifier.testTag("account-privacy-visibility"),
                ) { Text(stringResource(action)) }
            }
        }
        when (state.erasure) {
            CommunityErasureState.Unavailable, CommunityErasureState.Ready -> {
                if (gateway.supportsDeletionRequest || state.erasure == CommunityErasureState.Ready) {
                    TextButton(
                        onClick = {
                            if (!running) {
                                running = true
                                failed = false
                                deletionUnavailable = false
                                scope.launch {
                                    try {
                                        if (gateway.refreshDeletionAvailability()) {
                                            begin(PrivacyReview.Reauthenticate)
                                        } else if (gateway.state.value.erasure != CommunityErasureState.Received) {
                                            deletionUnavailable = true
                                        }
                                    } finally {
                                        running = false
                                    }
                                }
                            }
                        },
                        enabled = !running,
                        modifier = Modifier.testTag("account-privacy-delete").accountRowWidth(compact),
                    ) {
                        Text(
                            stringResource(R.string.account_privacy_delete),
                            modifier = Modifier.accountRowWidth(compact),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            CommunityErasureState.Received -> Text(
                stringResource(R.string.account_privacy_received),
                modifier = Modifier.testTag("account-privacy-pending"),
            )
        }
        if (deletionUnavailable && state.erasure == CommunityErasureState.Unavailable) {
            Text(stringResource(R.string.account_privacy_delete_unavailable))
        }
        if (failed) Text(stringResource(R.string.account_privacy_failure))
    }
    review?.let { step ->
        PrivacyConsentDialog(
            step = step,
            shapeVisibilityOnly = gateway.shapeVisibilityOnly,
            enabled = !running && step.isCurrent(gateway.state.value),
            busy = running,
            askPassword = step == PrivacyReview.Reauthenticate && gateway.requiresDeletionPassword,
            dismiss = { review = null },
            proceed = { password ->
                if (!running && step.isCurrent(gateway.state.value)) {
                    running = true
                    scope.launch {
                        try {
                            val result = submitPrivacyStep(gateway, step, password)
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

private fun Modifier.accountRowWidth(compact: Boolean): Modifier = if (compact) fillMaxWidth() else this

private fun PrivacyReview.isCurrent(state: CommunityAccountPrivacyState): Boolean =
    when (this) {
        is PrivacyReview.Visibility -> state.visibility == expected && state.erasure != CommunityErasureState.Received
        PrivacyReview.Reauthenticate, is PrivacyReview.Delete -> state.erasure == CommunityErasureState.Ready
    }

private suspend fun submitPrivacyStep(
    gateway: CommunityAccountPrivacyGateway,
    step: PrivacyReview,
    password: String?,
): Pair<PrivacyReview?, Boolean> = try {
    when (step) {
        is PrivacyReview.Visibility -> null to gateway.setCommunityHidden(step.expected, !step.expected.hidden)
        PrivacyReview.Reauthenticate -> {
            val proof = gateway.reauthenticateForDeletion(password)
            proof?.let { PrivacyReview.Delete(it) } to (proof != null)
        }
        is PrivacyReview.Delete -> null to step.consent.requestDeletion()
    }
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null to false
}

private fun visibilityLabel(hidden: Boolean, shapesOnly: Boolean) = when {
    shapesOnly && hidden -> R.string.account_privacy_show_shapes
    shapesOnly -> R.string.account_privacy_hide_shapes
    hidden -> R.string.account_privacy_restore
    else -> R.string.account_privacy_hide
}

@Composable
private fun PrivacyConsentDialog(
    step: PrivacyReview,
    shapeVisibilityOnly: Boolean,
    enabled: Boolean,
    busy: Boolean,
    askPassword: Boolean,
    dismiss: () -> Unit,
    proceed: (String?) -> Unit,
) {
    val title = when (step) {
        is PrivacyReview.Visibility ->
            visibilityLabel(step.expected.hidden, shapeVisibilityOnly)
        else -> R.string.account_privacy_delete
    }
    val body = when (step) {
        is PrivacyReview.Visibility ->
            when {
                shapeVisibilityOnly && step.expected.hidden -> R.string.account_privacy_show_shapes_body
                shapeVisibilityOnly -> R.string.account_privacy_hide_shapes_body
                step.expected.hidden -> R.string.account_privacy_restore_body
                else -> R.string.account_privacy_hide_body
            }
        PrivacyReview.Reauthenticate -> R.string.account_privacy_reauth_body
        is PrivacyReview.Delete -> R.string.account_privacy_delete_body
    }
    var password by remember(step) { mutableStateOf("") }
    val dismissAndClear = {
        password = ""
        dismiss()
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismissAndClear() },
        title = { Text(stringResource(title)) },
        text = {
            Column {
                Text(stringResource(body))
                if (askPassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        modifier = Modifier.testTag("account-privacy-password"),
                        enabled = !busy,
                        label = { Text(stringResource(R.string.account_privacy_password)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val ephemeral = password.takeIf { askPassword }
                    password = ""
                    proceed(ephemeral)
                },
                enabled = enabled && (!askPassword || password.isNotEmpty()),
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
                onClick = dismissAndClear,
                enabled = !busy,
                modifier = Modifier.testTag("account-privacy-cancel"),
            ) { Text(stringResource(R.string.community_cancel)) }
        },
    )
}
