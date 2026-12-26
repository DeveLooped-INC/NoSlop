package com.noslop.app.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import com.noslop.app.NoSlopApp
import com.noslop.app.ui.theme.AccentGreen
import com.noslop.app.ui.theme.PrimaryBlack
import com.noslop.app.ui.theme.SurfaceDark
import com.noslop.app.ui.theme.TextLight
import com.noslop.app.ui.theme.TextMuted
import com.noslop.app.util.AppScopes
import com.noslop.app.util.tr
import kotlinx.coroutines.launch

/**
 * NOSLOP_HUB_BUILD_NOTICE_V1: at each start, a build without the HUB says that the profile's Home HUB still
 * takes in its messages. Without it a build picked by mistake lost every DM without a word (2026-12-25).
 */
@Composable
fun HubBuildNotice() {
    var checked by rememberSaveable { mutableStateOf(false) }
    var show by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!checked) {
            show = NoSlopApp.repository.hubLinkWithoutHubBuild()
            checked = true
        }
    }
    if (!show) return
    AlertDialog(
        onDismissRequest = { show = false },
        containerColor = SurfaceDark,
        title = { Text("This build has no HUB".tr, color = TextLight, fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "This profile is linked to a Home HUB, which still receives its messages. This build can't fetch them, so new messages don't reach this phone. Install the NoSlop build with the HUB over this one: your profile and chats stay.".tr,
                color = TextMuted
            )
        },
        confirmButton = {
            Button(
                onClick = { show = false },
                colors = ButtonDefaults.buttonColors(containerColor = AccentGreen, contentColor = PrimaryBlack)
            ) { Text("OK".tr) }
        },
        dismissButton = {
            TextButton(onClick = {
                show = false
                AppScopes.io.launch { NoSlopApp.repository.silenceHubBuildNotice() }
            }) { Text("Don't show again".tr, color = TextMuted) }
        }
    )
}
