package com.alroy.pointify.community

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

private val badgeLilac = Color(0xFFEADFFF)
private val badgeInk = Color(0xFF382263)
private val badgeGlow = Color(0x4D9771E4)

@Composable
fun CommunityOwnDesignBadge() {
    Surface(shape = MaterialTheme.shapes.small, color = badgeLilac, contentColor = badgeInk) {
        Text(
            stringResource(R.string.community_my_design_badge),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall.copy(shadow = Shadow(badgeGlow, blurRadius = 4f)),
            maxLines = 1,
        )
    }
}
