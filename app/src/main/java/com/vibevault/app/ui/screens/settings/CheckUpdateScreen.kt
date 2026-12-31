package com.vibevault.app.ui.screens.settings

import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.vibevault.app.BuildConfig
import com.vibevault.app.R
import com.vibevault.app.core.updater.AppRelease
import com.vibevault.app.core.updater.UpdateManager
import com.vibevault.app.core.updater.UpdateState
import com.vibevault.app.ui.components.FrostedTopBarScaffold
import com.vibevault.app.ui.components.LocalBottomBarPadding
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
class CheckUpdateViewModel @Inject constructor(val updater: UpdateManager) : ViewModel()

@Composable
fun CheckUpdateScreen(
    navController: NavController,
    viewModel: CheckUpdateViewModel = hiltViewModel(),
) {
    val updater = viewModel.updater
    val state by updater.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (updater.state.value !is UpdateState.Ready) updater.check()
    }

    val newRelease = when (val s = state) {
        is UpdateState.Available -> s.release
        is UpdateState.Downloading -> s.release
        is UpdateState.Ready -> s.release
        is UpdateState.Failed -> s.release
        else -> null
    }
    val release = newRelease ?: (state as? UpdateState.UpToDate)?.release

    FrostedTopBarScaffold(
        title = "Check for updates",
        onBack = { navController.navigateUp() },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = LocalBottomBarPadding.current + 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(top = innerPadding.calculateTopPadding(), start = 20.dp, end = 20.dp),
            ) {
                Banner()
                Spacer(Modifier.height(20.dp))
                if (release != null) {
                    Changelog(title = if (newRelease != null) "What's new" else "Last update", release = release)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(14.dp))
                UpdateInformation(release = newRelease)
                Spacer(Modifier.height(16.dp))
            }
            UpdateAction(
                state = state,
                onCheck = updater::check,
                onDownload = updater::download,
                onInstall = updater::install,
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun Banner() {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(2f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_app_logo),
            contentDescription = null,
            modifier = Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)),
        )
        Spacer(Modifier.width(16.dp))
        Text("VibeVault", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Changelog(title: String, release: AppRelease) {
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(12.dp))
    if (release.changelog.isEmpty()) {
        Text(
            "This release has no notes.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    release.changelog.forEach { item ->
        Text("•  ${item.title}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        item.description?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 3.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun UpdateInformation(release: AppRelease?) {
    val context = LocalContext.current
    Text("Update information", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    InfoLine("Your version", "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
    if (release != null) {
        InfoLine("New version", release.versionName)
        InfoLine("Size", Formatter.formatShortFileSize(context, release.sizeBytes))
        releaseDate(release.publishedAt)?.let { InfoLine("Released", it) }
    }
}

private fun releaseDate(publishedAt: String): String? = runCatching {
    DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withZone(ZoneId.systemDefault()).format(Instant.parse(publishedAt))
}.getOrNull()

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Text("•  $label: ", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun UpdateAction(
    state: UpdateState,
    onCheck: () -> Unit,
    onDownload: (AppRelease) -> Unit,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (state is UpdateState.Failed) {
            Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(10.dp))
        }
        if (state is UpdateState.UpToDate) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("You're on the latest version", style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(10.dp))
        }
        when (state) {
            is UpdateState.Downloading -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Downloading update…", style = MaterialTheme.typography.bodyMedium)
                    Text("${(state.progress * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                )
            }
            is UpdateState.Ready -> ActionButton("Install update", Icons.Rounded.Download, onInstall)
            is UpdateState.Available -> ActionButton("Update now", Icons.Rounded.SystemUpdate) { onDownload(state.release) }
            is UpdateState.Failed -> ActionButton("Try again", Icons.Rounded.Refresh) {
                state.release?.let(onDownload) ?: onCheck()
            }
            is UpdateState.Checking -> ActionButton("Checking for updates…", icon = null, onClick = {})
            else -> ActionButton("Check for updates", Icons.Rounded.Refresh, onCheck)
        }
    }
}

/** Without an [icon] the button is busy: it shows a spinner and cannot be pressed. */
@Composable
private fun ActionButton(text: String, icon: ImageVector?, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = icon != null, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        } else {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        Spacer(Modifier.width(8.dp))
        Text(text, fontWeight = FontWeight.Bold)
    }
}
