package com.alroy.pointify.community

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
fun CommunityAccountRoute(
    controller: CommunityAccountController,
    googleAvailable: Boolean,
    modifier: Modifier = Modifier,
    privacy: CommunityAccountPrivacyGateway? = null,
) {
    val state by controller.state.collectAsState()
    CommunityAccountPanel(
        state, googleAvailable,
        controller::emailSignIn, controller::googleSignIn, controller::resetPassword,
        controller::sendVerification, controller::refreshVerification, controller::signOut, modifier,
        onCreateAccount = controller::createAccount,
        privacy = privacy,
    )
}

/** Open the same account actions without making guests scroll past the catalog. */
@Composable
fun CommunityAccountEntry(
    controller: CommunityAccountController,
    googleAvailable: Boolean,
    modifier: Modifier = Modifier,
    labelOverride: Int? = null
) {
    val state by controller.state.collectAsState()
    if (state.status == CommunityAccountStatus.VERIFIED) return
    var open by remember(controller) { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = modifier) {
        val label = if (state.status == CommunityAccountStatus.SIGNED_OUT) {
            R.string.community_sign_in
        } else {
            R.string.community_verify_email
        }
        Text(stringResource(labelOverride ?: label))
    }
    if (open) CommunityAccountDialog(controller, googleAvailable) { open = false }
}

@Composable
fun CommunityAccountDialog(
    controller: CommunityAccountController,
    googleAvailable: Boolean,
    dismiss: () -> Unit,
) {
    Dialog(onDismissRequest = dismiss) {
        Surface(
            modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().testTag("community-account-dialog"),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.fillMaxWidth()) {
                val close = stringResource(R.string.community_close)
                IconButton(
                    onClick = dismiss,
                    modifier = Modifier.align(Alignment.End).padding(end = 4.dp)
                        .semantics { contentDescription = close }
                ) {
                    Text("×", style = MaterialTheme.typography.headlineSmall)
                }
                CommunityAccountRoute(
                    controller,
                    googleAvailable,
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                )
            }
        }
    }
}
