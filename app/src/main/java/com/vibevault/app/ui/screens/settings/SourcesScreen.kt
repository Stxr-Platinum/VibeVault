/**
 * Adapted from Obsidian-Music
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.vibevault.app.constants.SaavnAudioQuality
import com.vibevault.app.constants.SaavnAudioQualityKey
import com.vibevault.app.data.sources.SourceConfig
import com.vibevault.app.data.sources.SourceHealth
import com.vibevault.app.data.sources.SourceKind
import com.vibevault.app.ui.components.DefaultDialog
import com.vibevault.app.ui.components.EnumDialog
import com.vibevault.app.ui.components.FrostedTopBarScaffold
import com.vibevault.app.ui.components.LocalBottomBarPadding
import com.vibevault.app.ui.components.SettingsSwitch
import com.vibevault.app.ui.viewmodel.AddonVerdict
import com.vibevault.app.ui.viewmodel.SourcesViewModel
import com.vibevault.app.utils.rememberEnumPreference
import kotlinx.coroutines.launch

private val Good = Color(0xFF10B981)
private val Unsure = Color(0xFFF59E0B)

/** Where songs are streamed from: Spotify on top, then every other source in the order it is tried. */
@Composable
fun SourcesScreen(
    navController: NavController,
    viewModel: SourcesViewModel = hiltViewModel(),
) {
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val health by viewModel.health.collectAsStateWithLifecycle()
    val spotifyOn by viewModel.spotifyOn.collectAsStateWithLifecycle()
    val spotifyConnected by viewModel.spotifyConnected.collectAsStateWithLifecycle()
    val (saavnQuality, setSaavnQuality) = rememberEnumPreference(SaavnAudioQualityKey, SaavnAudioQuality.QUALITY_320)

    var confirmSaavn by remember { mutableStateOf<SourceConfig?>(null) }
    var choosingQuality by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SourceConfig?>(null) }
    var adding by remember { mutableStateOf(false) }

    val addons = sources.filter { it.kind == SourceKind.ADDON }
    val checking = health.values.any { it == null }

    // Runs again on the way back to this screen, and when an add-on is added, changed or switched on.
    LifecycleResumeEffect(addons.map { Triple(it.id, it.baseUrl, it.enabled) }.sortedBy { it.first }) {
        viewModel.checkAddons()
        onPauseOrDispose {}
    }

    FrostedTopBarScaffold(
        title = "Sources",
        onBack = { navController.navigateUp() },
        actions = {
            if (addons.any { it.enabled }) {
                IconButton(onClick = viewModel::checkAddons, enabled = !checking) {
                    if (checking) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Check add-ons again")
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(
                    top = innerPadding.calculateTopPadding() + 16.dp,
                    start = 16.dp,
                    end = 16.dp,
                    bottom = LocalBottomBarPadding.current + 16.dp,
                ),
        ) {
            SourceCard {
                SourceRow(
                    icon = Icons.Rounded.MusicNote,
                    title = "Spotify",
                    subtitle = when {
                        !spotifyConnected -> "Not connected"
                        spotifyOn -> "Spotify songs play in Spotify's own player"
                        else -> "Off. Spotify songs play from the sources below"
                    },
                ) {
                    SettingsSwitch(
                        checked = spotifyConnected && spotifyOn,
                        onCheckedChange = viewModel::setSpotifyOn,
                        enabled = spotifyConnected,
                    )
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, top = 24.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Source order", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(
                    "Tried in priority order",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SourceCard {
                sources.forEachIndexed { index, source ->
                    val state = health[source.id]
                    SourceRow(
                        position = index + 1,
                        icon = when (source.kind) {
                            SourceKind.ADDON -> Icons.Rounded.Extension
                            SourceKind.JIOSAAVN -> Icons.Rounded.GraphicEq
                            SourceKind.YOUTUBE -> Icons.Rounded.PlayCircle
                        },
                        title = source.displayName,
                        subtitle = when (source.kind) {
                            SourceKind.YOUTUBE -> "The full catalogue. Always on"
                            SourceKind.JIOSAAVN -> if (source.enabled) saavnQuality.toLabel() else "Off"
                            SourceKind.ADDON -> if (source.enabled) state.label() else "Off"
                        },
                        subtitleColor = if (source.kind == SourceKind.ADDON && source.enabled) state.color() else MaterialTheme.colorScheme.onSurfaceVariant,
                        details = source.details().takeIf { source.kind == SourceKind.ADDON && source.enabled && state is SourceHealth.Ok },
                        onClick = when (source.kind) {
                            SourceKind.ADDON -> ({ editing = source })
                            SourceKind.JIOSAAVN -> ({ choosingQuality = true })
                            SourceKind.YOUTUBE -> null
                        },
                    ) {
                        MoveButton(Icons.Rounded.KeyboardArrowUp, "Move ${source.displayName} up", index > 0) { viewModel.move(source, -1) }
                        MoveButton(Icons.Rounded.KeyboardArrowDown, "Move ${source.displayName} down", index < sources.lastIndex) { viewModel.move(source, 1) }
                        if (source.kind == SourceKind.YOUTUBE) {
                            Text(
                                "Default",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        } else {
                            SettingsSwitch(
                                checked = source.enabled,
                                onCheckedChange = { on ->
                                    if (on && source.kind == SourceKind.JIOSAAVN) confirmSaavn = source else viewModel.setEnabled(source, on)
                                },
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                }
                SourceRow(
                    icon = Icons.Rounded.Add,
                    title = "Add add-on source",
                    subtitle = "Connect a music server by its address",
                    onClick = { adding = true },
                )
            }
        }
    }

    confirmSaavn?.let { source ->
        DefaultDialog(
            onDismiss = { confirmSaavn = null },
            title = { Text("Turn on JioSaavn?") },
            buttons = {
                TextButton(onClick = { confirmSaavn = null }) { Text("Cancel") }
                TextButton(onClick = {
                    viewModel.setEnabled(source, true)
                    confirmSaavn = null
                }) { Text("Turn on") }
            },
        ) {
            Text("JioSaavn streams at up to 320 kbps. Songs are matched by name, so now and then a remix or another version may play instead.")
        }
    }

    if (choosingQuality) {
        EnumDialog(
            onDismiss = { choosingQuality = false },
            onSelect = {
                setSaavnQuality(it)
                viewModel.onQualityChanged()
                choosingQuality = false
            },
            title = "JioSaavn quality",
            current = saavnQuality,
            values = SaavnAudioQuality.entries,
            valueText = { it.toLabel() },
        )
    }

    if (adding || editing != null) {
        AddonEditorDialog(
            source = editing,
            health = editing?.let { health[it.id] },
            verify = viewModel::verify,
            onSave = viewModel::save,
            onDelete = viewModel::delete,
            onDismiss = {
                adding = false
                editing = null
            },
        )
    }
}

private fun SourceHealth?.label(): String = when (this) {
    null -> "Checking connection…"
    is SourceHealth.Ok -> listOfNotNull("Connected", detail).joinToString(" · ")
    is SourceHealth.Rejected -> "Not working · $reason"
    is SourceHealth.Unreachable -> "Not working · $reason"
}

@Composable
private fun SourceHealth?.color(): Color = when (this) {
    null -> MaterialTheme.colorScheme.onSurfaceVariant
    is SourceHealth.Ok -> Good
    is SourceHealth.Rejected -> MaterialTheme.colorScheme.error
    is SourceHealth.Unreachable -> Unsure
}

private fun SourceConfig.details(): String = listOfNotNull(
    when {
        supportsDolbyAtmos -> "Dolby Atmos"
        supportsHiRes -> "Hi-Res lossless"
        supportsLossless -> "Lossless"
        else -> null
    },
    if (allowDownloads) "Downloads allowed" else "No downloads",
).joinToString(" · ")

@Composable
private fun SourceCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)),
    ) { content() }
}

@Composable
private fun SourceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    position: Int? = null,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    details: String? = null,
    onClick: (() -> Unit)? = null,
    controls: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (position != null) {
            Text(
                "#$position",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(26.dp),
            )
        }
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (details != null) {
                Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(4.dp))
        controls()
    }
}

@Composable
private fun MoveButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(32.dp)) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(20.dp))
    }
}

/** Adds an add-on or changes [source]. Only an address whose audio opens can be saved. */
@Composable
private fun AddonEditorDialog(
    source: SourceConfig?,
    health: SourceHealth?,
    verify: suspend (String, SourceConfig?) -> AddonVerdict,
    onSave: (SourceConfig, SourceHealth) -> Unit,
    onDelete: (SourceConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf(source?.baseUrl.orEmpty()) }
    var label by remember { mutableStateOf(source?.label.orEmpty()) }
    var status by remember { mutableStateOf(health) }
    var details by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun test(save: Boolean) {
        testing = true
        status = null
        details = null
        scope.launch {
            val verdict = verify(url.trim(), source)
            testing = false
            status = verdict.health
            val found = verdict.config ?: return@launch
            if (label.isBlank()) label = found.displayName
            if (verdict.health !is SourceHealth.Ok) return@launch
            details = found.details()
            if (save) {
                onSave(found.copy(label = label.trim()), verdict.health)
                onDismiss()
            }
        }
    }

    if (confirmDelete && source != null) {
        DefaultDialog(
            onDismiss = { confirmDelete = false },
            title = { Text("Delete source?") },
            buttons = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                TextButton(onClick = {
                    onDelete(source)
                    onDismiss()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
        ) {
            Text("\"${source.displayName}\" will be removed from your sources.")
        }
        return
    }

    DefaultDialog(
        onDismiss = onDismiss,
        title = { Text(if (source == null) "Add add-on source" else "Edit source") },
        buttons = {
            if (source != null) {
                TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
            TextButton(onClick = onDismiss) { Text("Cancel") }
            TextButton(onClick = { test(save = true) }, enabled = !testing && url.isNotBlank()) {
                Text(if (source == null) "Add" else "Save")
            }
        },
    ) {
        OutlinedTextField(
            value = url,
            onValueChange = {
                url = it
                status = null
                details = null
            },
            label = { Text("Server address") },
            placeholder = { Text("https://my-addon.example.com") },
            singleLine = true,
            enabled = !testing,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = label,
            onValueChange = { label = it },
            label = { Text("Name (optional)") },
            singleLine = true,
            enabled = !testing,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        if (testing || status != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(status.color().copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (testing) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                }
                Column {
                    Text(
                        if (testing) "Checking the server, its search and its audio…" else status.label(),
                        color = status.color(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    details?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(
            onClick = { test(save = false) },
            enabled = !testing && url.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (testing) "Testing…" else "Test connection") }
    }
}
