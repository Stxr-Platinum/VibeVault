// Adapted from BitChord (UpdateAvailableDialog.kt), GPL-3.0.
package com.vibevault.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vibevault.app.core.updater.AppRelease
import com.vibevault.app.core.updater.UpdateManager
import com.vibevault.app.core.updater.UpdateState
import com.vibevault.app.core.updater.newRelease
import com.vibevault.app.ui.screens.settings.CheckUpdateViewModel

private const val RELEASES_PAGE = "https://github.com/Stxr-Platinum/VibeVault/releases/latest"

/** Opens the update pop-up by itself, once per launch, when a newer release is found. */
@Composable
fun UpdateNotice(onUpdateScreen: Boolean, viewModel: CheckUpdateViewModel = hiltViewModel()) {
    val state by viewModel.updater.state.collectAsStateWithLifecycle()
    var announced by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(false) }
    val found = state.newRelease != null
    LaunchedEffect(found) {
        if (found && !announced) {
            announced = true
            open = !onUpdateScreen // that screen already shows the same news
        }
    }
    if (open) UpdateAvailableDialog(viewModel.updater, onDismiss = { open = false })
}

/** Shows [button] while an update is waiting; its click reopens the pop-up. */
@Composable
fun UpdateButton(
    viewModel: CheckUpdateViewModel = hiltViewModel(),
    button: @Composable (description: String, onClick: () -> Unit) -> Unit,
) {
    val state by viewModel.updater.state.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    val release = state.newRelease ?: return
    button("Update available: v${release.versionName}") { open = true }
    if (open) UpdateAvailableDialog(viewModel.updater, onDismiss = { open = false })
}

@Composable
private fun UpdateAvailableDialog(updater: UpdateManager, onDismiss: () -> Unit) {
    val state by updater.state.collectAsStateWithLifecycle()
    val release = state.newRelease ?: return
    val uriHandler = LocalUriHandler.current

    FloatingFrostedDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.width(270.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Software Update", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = when (state) {
                    is UpdateState.Downloading -> "Downloading VibeVault ${release.versionName}…"
                    is UpdateState.Ready -> "VibeVault ${release.versionName} is ready to install."
                    is UpdateState.Failed -> "Couldn’t update to VibeVault ${release.versionName}."
                    else -> "VibeVault ${release.versionName} is available to download."
                },
                modifier = Modifier.padding(top = 4.dp),
                fontSize = 13.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Center,
            )
            (state as? UpdateState.Downloading)?.let { downloading ->
                LinearProgressIndicator(
                    progress = { downloading.progress },
                    modifier = Modifier.padding(top = 12.dp).fillMaxWidth().height(4.dp),
                    trackColor = LocalContentColor.current.copy(alpha = 0.14f),
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }
            (state as? UpdateState.Failed)?.let { failed ->
                Text(
                    text = failed.message,
                    modifier = Modifier.padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Center,
                )
            }
            if (release.changelog.isNotEmpty()) ReleaseNotes(release)
        }
        when (state) {
            is UpdateState.Downloading -> AlertAction("Cancel", onClick = updater::cancelDownload)
            is UpdateState.Ready -> {
                AlertAction("Install Now", emphasised = true, onClick = updater::install)
                AlertAction("Later", onClick = onDismiss)
            }
            is UpdateState.Failed -> {
                AlertAction("Try Again", emphasised = true) { updater.download(release) }
                AlertAction("Open Releases Page") {
                    runCatching { uriHandler.openUri(RELEASES_PAGE) } // throws on a phone without a browser
                    onDismiss()
                }
            }
            else -> {
                AlertAction("Download Now", emphasised = true) { updater.download(release) }
                AlertAction("Remind Me Later", onClick = onDismiss)
            }
        }
    }
}

@Composable
private fun ReleaseNotes(release: AppRelease) {
    val faded = LocalContentColor.current.copy(alpha = 0.6f)
    AlertRule(Modifier.padding(top = 12.dp))
    Text(
        "What’s new",
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        color = faded,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
        release.changelog.forEach { item ->
            Text("•  ${item.title}", fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
            item.description?.let {
                Text(it, Modifier.padding(start = 12.dp), color = faded, fontSize = 13.sp, lineHeight = 17.sp)
            }
        }
    }
}

/** Full-width row under a hairline, as in an iOS alert. */
@Composable
private fun AlertAction(label: String, emphasised: Boolean = false, onClick: () -> Unit) {
    AlertRule()
    Box(
        modifier = Modifier.fillMaxWidth().height(44.dp).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = MaterialTheme.colorScheme.primary,
            fontSize = 17.sp,
            fontWeight = if (emphasised) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun AlertRule(modifier: Modifier = Modifier) =
    HorizontalDivider(modifier, thickness = 0.5.dp, color = LocalContentColor.current.copy(alpha = 0.14f))
