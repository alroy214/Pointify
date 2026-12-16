package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

enum class CommunityAccountStatus { SIGNED_OUT, UNVERIFIED, VERIFIED }
data class CommunityAccountUi(
    val status: CommunityAccountStatus = CommunityAccountStatus.SIGNED_OUT,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val requestSent: Boolean = false,
    val googleProblem: GoogleSignInProblem? = null,
)

/** UI only: caller serializes auth actions, clears session state and supplies account status. */
@Composable
fun CommunityAccountPanel(
    state: CommunityAccountUi,
    googleAvailable: Boolean,
    onEmailSignIn: (String, String) -> Unit,
    onGoogleSignIn: () -> Unit,
    onResetPassword: (String) -> Unit,
    onSendVerification: () -> Unit,
    onRefreshVerification: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    onCreateAccount: ((String, String) -> Unit)? = null,
    privacy: CommunityAccountPrivacyGateway? = null,
) {
    // Never save a password to SavedStateHandle, persistent preferences or rememberSaveable.
    var email by remember(state.status) { mutableStateOf("") }
    var password by remember(state.status) { mutableStateOf("") }
    var passwordVisible by remember(state.status) { mutableStateOf(false) }
    fun clearPassword() {
        passwordVisible = false
        password = ""
    }
    Column(modifier.widthIn(max = 440.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.status != CommunityAccountStatus.VERIFIED) {
            Text(stringResource(if (state.status == CommunityAccountStatus.SIGNED_OUT)
                R.string.community_sign_in else R.string.community_my_profile),
                style = MaterialTheme.typography.titleLarge)
        }
        if (state.status == CommunityAccountStatus.SIGNED_OUT) {
            Text(stringResource(R.string.community_account_notice), style = MaterialTheme.typography.bodySmall)
        }
        if (state.busy) CircularProgressIndicator()
        if (state.failed) Text(stringResource(R.string.community_account_failed))
        val googleMessage = when (state.googleProblem) {
            GoogleSignInProblem.UNAVAILABLE -> R.string.community_google_unavailable
            GoogleSignInProblem.ACCOUNT_NOT_AVAILABLE -> R.string.community_google_no_account
            GoogleSignInProblem.FAILED -> R.string.community_google_failed
            GoogleSignInProblem.CANCELED, null -> null
        }
        if (state.status == CommunityAccountStatus.SIGNED_OUT && googleMessage != null) {
            Text(
                stringResource(googleMessage),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (state.requestSent) Text(stringResource(R.string.community_account_request_sent))
        when (state.status) {
            CommunityAccountStatus.SIGNED_OUT -> {
                OutlinedTextField(
                    email, { email = it }, label = { Text(stringResource(R.string.community_email)) },
                    enabled = !state.busy, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    password, { password = it },
                    label = { Text(stringResource(R.string.community_password)) },
                    enabled = !state.busy, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(enabled = !state.busy, onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                painterResource(if (passwordVisible) R.drawable.ic_password_hide else R.drawable.ic_password_show),
                                contentDescription = stringResource(if (passwordVisible) {
                                    R.string.community_hide_password
                                } else {
                                    R.string.community_show_password
                                })
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { clearPassword(); onResetPassword(email.trim()) },
                        enabled = !state.busy && email.isNotBlank()) {
                        Text(stringResource(R.string.community_forgot_password))
                    }
                }
                Button(modifier = Modifier.fillMaxWidth(), onClick = {
                    val submitted = password
                    clearPassword()
                    onEmailSignIn(email.trim(), submitted)
                }, enabled = !state.busy && email.isNotBlank() && password.isNotEmpty()) {
                    Text(stringResource(R.string.community_sign_in))
                }
                if (onCreateAccount != null) {
                    TextButton(
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                        enabled = !state.busy && email.isNotBlank() && password.isNotEmpty(),
                        onClick = {
                            val submitted = password
                            clearPassword()
                            onCreateAccount(email.trim(), submitted)
                        }
                    ) {
                        Text(stringResource(R.string.community_create_account))
                    }
                }
                if (googleAvailable) {
                    HorizontalDivider()
                    Button(modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White, contentColor = Color(0xFF1F1F1F)), onClick = {
                        clearPassword()
                        onGoogleSignIn()
                    }, enabled = !state.busy) {
                        Icon(painterResource(R.drawable.ic_google_g), contentDescription = null,
                            modifier = Modifier.size(18.dp), tint = Color.Unspecified)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.community_sign_in_google))
                    }
                }
            }
            CommunityAccountStatus.UNVERIFIED -> {
                Text(stringResource(R.string.community_verify_email))
                TextButton(onClick = onSendVerification, enabled = !state.busy) { Text(stringResource(R.string.community_send_verification)) }
                TextButton(onClick = onRefreshVerification, enabled = !state.busy) { Text(stringResource(R.string.community_refresh_account)) }
            }
            CommunityAccountStatus.VERIFIED -> Text(stringResource(R.string.community_account_ready))
        }
        if (state.status == CommunityAccountStatus.UNVERIFIED && privacy != null) {
            CommunityAccountPrivacyPanel(privacy)
        }
        if (state.status != CommunityAccountStatus.SIGNED_OUT) {
            TextButton(onClick = onSignOut, enabled = !state.busy) { Text(stringResource(R.string.community_sign_out)) }
        }
    }
}
