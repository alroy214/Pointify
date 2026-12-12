package com.alroy.pointify.community

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier

@Composable
fun CommunityAccountRoute(
    controller: CommunityAccountController,
    googleAvailable: Boolean,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    CommunityAccountPanel(state, googleAvailable,
        controller::emailSignIn, controller::googleSignIn, controller::resetPassword,
        controller::sendVerification, controller::refreshVerification, controller::signOut, modifier)
}
