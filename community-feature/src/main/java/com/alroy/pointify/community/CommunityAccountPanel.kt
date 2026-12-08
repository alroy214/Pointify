package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

enum class CommunityAccountStatus { SIGNED_OUT, UNVERIFIED, VERIFIED }
data class CommunityAccountUi(
    val status: CommunityAccountStatus = CommunityAccountStatus.SIGNED_OUT,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val requestSent: Boolean = false,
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
) {
    // Never save a password to SavedStateHandle, persistent preferences or rememberSaveable.
    var email by remember(state.status) { mutableStateOf("") }
    var password by remember(state.status) { mutableStateOf("") }
    var emailOpen by remember(state.status, googleAvailable) { mutableStateOf(!googleAvailable) }
    Column(modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(if (state.status == CommunityAccountStatus.SIGNED_OUT)
            R.string.community_sign_in else R.string.community_account),
            style = MaterialTheme.typography.titleLarge)
        if (state.status != CommunityAccountStatus.VERIFIED) {
            Text(stringResource(R.string.community_account_notice), style = MaterialTheme.typography.bodySmall)
        }
        if (state.busy) CircularProgressIndicator()
        if (state.failed) Text(stringResource(R.string.community_account_failed))
        if (state.requestSent) Text(stringResource(R.string.community_account_request_sent))
        when (state.status) {
            CommunityAccountStatus.SIGNED_OUT -> {
                if (googleAvailable) {
                    Button(modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White, contentColor = Color(0xFF1F1F1F)), onClick = {
                        password = ""
                        onGoogleSignIn()
                    }, enabled = !state.busy) {
                        Icon(painterResource(R.drawable.ic_google_g), contentDescription = null,
                            modifier = Modifier.size(18.dp), tint = Color.Unspecified)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.community_sign_in_google))
                    }
                    HorizontalDivider()
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !state.busy, onClick = {
                        emailOpen = !emailOpen
                        if (!emailOpen) password = ""
                    }) {
                        Text(stringResource(
                            if (emailOpen) R.string.community_hide_email else R.string.community_continue_email
                        ))
                    }
                }
                if (emailOpen) {
                    OutlinedTextField(email, { email = it }, label = { Text(stringResource(R.string.community_email)) },
                        enabled = !state.busy, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.community_password)) },
                        enabled = !state.busy, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth())
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                        val submitted = password
                        password = ""
                        onEmailSignIn(email.trim(), submitted)
                    }, enabled = !state.busy && email.isNotBlank() && password.isNotEmpty()) {
                        Text(stringResource(R.string.community_sign_in))
                    }
                    TextButton(onClick = { password = ""; onResetPassword(email.trim()) },
                        enabled = !state.busy && email.isNotBlank()) { Text(stringResource(R.string.community_reset_password)) }
                }
            }
            CommunityAccountStatus.UNVERIFIED -> {
                Text(stringResource(R.string.community_verify_email))
                TextButton(onClick = onSendVerification, enabled = !state.busy) { Text(stringResource(R.string.community_send_verification)) }
                TextButton(onClick = onRefreshVerification, enabled = !state.busy) { Text(stringResource(R.string.community_refresh_account)) }
            }
            CommunityAccountStatus.VERIFIED -> Text(stringResource(R.string.community_account_ready))
        }
        if (state.status != CommunityAccountStatus.SIGNED_OUT) {
            TextButton(onClick = onSignOut, enabled = !state.busy) { Text(stringResource(R.string.community_sign_out)) }
        }
    }
}
