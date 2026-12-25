/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.vibevault.app.R
import com.vibevault.app.constants.AudioNormalizationKey
import com.vibevault.app.constants.AudioOffload
import com.vibevault.app.constants.AudioQuality
import com.vibevault.app.constants.AudioQualityKey
import com.vibevault.app.constants.EnableSaavnStreamingKey
import com.vibevault.app.constants.SaavnAudioQuality
import com.vibevault.app.constants.SaavnAudioQualityKey
import com.vibevault.app.constants.CrossfadeCurve
import com.vibevault.app.constants.CrossfadeCurveKey
import com.vibevault.app.constants.CrossfadeDurationKey
import com.vibevault.app.constants.CrossfadeEnabledKey
import com.vibevault.app.constants.CrossfadeGaplessKey
import com.vibevault.app.constants.CrossfadeManualSkipKey
import com.vibevault.app.constants.EnableSponsorBlockKey
import com.vibevault.app.ui.components.CrossfadeCurvePreview
import com.vibevault.app.constants.AutoSkipNextOnErrorKey
import com.vibevault.app.constants.PauseOnMute
import com.vibevault.app.constants.ResumeOnBluetoothConnectKey
import com.vibevault.app.constants.SkipSilenceKey
import com.vibevault.app.constants.StopMusicOnTaskClearKey
import com.vibevault.app.ui.components.DefaultDialog
import com.vibevault.app.ui.components.EnumDialog
import com.vibevault.app.ui.components.Material3SettingsGroup
import com.vibevault.app.ui.components.Material3SettingsItem
import com.vibevault.app.utils.rememberEnumPreference
import com.vibevault.app.utils.rememberPreference
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSettings(
    navController: NavController,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    val (audioQuality, onAudioQualityChange) = rememberEnumPreference(
        AudioQualityKey,
        defaultValue = AudioQuality.AUTO
    )
    val (crossfadeEnabled, onCrossfadeEnabledChange) = rememberPreference(
        CrossfadeEnabledKey,
        defaultValue = false
    )
    val (crossfadeDuration, onCrossfadeDurationChange) = rememberPreference(
        CrossfadeDurationKey,
        defaultValue = 5f
    )
    val (crossfadeCurve, onCrossfadeCurveChange) = rememberEnumPreference(
        CrossfadeCurveKey,
        defaultValue = CrossfadeCurve.EASE_OUT_QUAD
    )
    val (crossfadeGapless, onCrossfadeGaplessChange) = rememberPreference(
        CrossfadeGaplessKey,
        defaultValue = true
    )
    val (crossfadeManualSkip, onCrossfadeManualSkipChange) = rememberPreference(
        CrossfadeManualSkipKey,
        defaultValue = true
    )
    val (sponsorBlockEnabled, _) = rememberPreference(
        EnableSponsorBlockKey,
        defaultValue = false
    )
    val (skipSilence, onSkipSilenceChange) = rememberPreference(
        SkipSilenceKey,
        defaultValue = false
    )
    val (audioNormalization, onAudioNormalizationChange) = rememberPreference(
        AudioNormalizationKey,
        defaultValue = true
    )

    val (audioOffload, onAudioOffloadChange) = rememberPreference(
        key = AudioOffload,
        defaultValue = false
    )

    val (autoSkipNextOnError, onAutoSkipNextOnErrorChange) = rememberPreference(
        AutoSkipNextOnErrorKey,
        defaultValue = false
    )
    val (stopMusicOnTaskClear, onStopMusicOnTaskClearChange) = rememberPreference(
        StopMusicOnTaskClearKey,
        defaultValue = false
    )
    val (pauseOnMute, onPauseOnMuteChange) = rememberPreference(
        PauseOnMute,
        defaultValue = false
    )
    val (resumeOnBluetoothConnect, onResumeOnBluetoothConnectChange) = rememberPreference(
        ResumeOnBluetoothConnectKey,
        defaultValue = false
    )
    val (saavnEnabled, _) = rememberPreference(
        EnableSaavnStreamingKey,
        defaultValue = true
    )
    val (saavnQuality, _) = rememberEnumPreference(
        SaavnAudioQualityKey,
        defaultValue = SaavnAudioQuality.QUALITY_320
    )

    var showAudioQualityDialog by remember {
        mutableStateOf(false)
    }

    if (showAudioQualityDialog) {
        EnumDialog(
            onDismiss = { showAudioQualityDialog = false },
            onSelect = {
                onAudioQualityChange(it)
                showAudioQualityDialog = false
            },
            title = stringResource(R.string.audio_quality),
            current = audioQuality,
            values = AudioQuality.values().toList(),
            valueText = {
                when (it) {
                    AudioQuality.AUTO -> stringResource(R.string.audio_quality_auto)
                    AudioQuality.HIGH -> stringResource(R.string.audio_quality_high)
                    AudioQuality.LOW -> stringResource(R.string.audio_quality_low)
                }
            }
        )
    }

    var showCrossfadeBetaDialog by remember { mutableStateOf(false) }
    var showCrossfadeCurveDialog by remember { mutableStateOf(false) }

    if (showCrossfadeCurveDialog) {
        EnumDialog(
            onDismiss = { showCrossfadeCurveDialog = false },
            onSelect = {
                onCrossfadeCurveChange(it)
                showCrossfadeCurveDialog = false
            },
            title = stringResource(R.string.crossfade_curve),
            current = crossfadeCurve,
            values = CrossfadeCurve.entries,
            valueText = {
                when (it) {
                    CrossfadeCurve.EQUAL_POWER -> stringResource(R.string.crossfade_curve_entry_equal_power)
                    CrossfadeCurve.EASE_OUT_QUAD -> stringResource(R.string.crossfade_curve_entry_ease_out_quad)
                    CrossfadeCurve.EASE_OUT_CUBIC -> stringResource(R.string.crossfade_curve_entry_ease_out_cubic)
                    CrossfadeCurve.SMOOTHSTEP -> stringResource(R.string.crossfade_curve_entry_smoothstep)
                }
            }
        )
    }

    if (showCrossfadeBetaDialog) {
        DefaultDialog(
            onDismiss = { showCrossfadeBetaDialog = false },
            title = { Text(stringResource(R.string.crossfade_beta_title)) },
            buttons = {
                TextButton(onClick = { showCrossfadeBetaDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
                TextButton(onClick = {
                    showCrossfadeBetaDialog = false
                    onCrossfadeEnabledChange(true)
                }) {
                    Text(stringResource(R.string.enable))
                }
            }
        ) {
            Text(stringResource(R.string.crossfade_beta_message))
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.player_and_audio)) },
                navigationIcon = {
                    IconButton(onClick = navController::navigateUp) {
                        Icon(
                            painter = painterResource(R.drawable.arrow_back),
                            contentDescription = null
                        )
                    }
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        Column(
            Modifier
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Material3SettingsGroup(
                title = stringResource(R.string.player),
                items = buildList {
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.graphic_eq),
                        title = { Text(stringResource(R.string.audio_quality)) },
                        description = {
                            Text(
                                when (audioQuality) {
                                    AudioQuality.AUTO -> stringResource(R.string.audio_quality_auto)
                                    AudioQuality.HIGH -> stringResource(R.string.audio_quality_high)
                                    AudioQuality.LOW -> stringResource(R.string.audio_quality_low)
                                }
                            )
                        },
                        onClick = { showAudioQualityDialog = true },
                        isExpressive = true
                    ))
                    // JioSaavn settings navigation
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.graphic_eq),
                        title = { Text(stringResource(R.string.jiosaavn_settings)) },
                        description = {
                            Text(
                                if (saavnEnabled) {
                                    saavnQuality.toLabel()
                                } else {
                                    stringResource(R.string.jiosaavn_streaming_disabled)
                                }
                            )
                        },
                        onClick = { navController.navigate("settings/player/jio") },
                        isExpressive = true
                    ))
                    // SponsorBlock settings navigation
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.fast_forward),
                        title = { Text(stringResource(R.string.sponsorblock)) },
                        description = { Text(stringResource(R.string.sponsorblock_desc)) },
                        trailingContent = {
                            Text(
                                if (sponsorBlockEnabled) {
                                    stringResource(R.string.enabled)
                                } else {
                                    stringResource(R.string.disabled)
                                }
                            )
                        },
                        onClick = { navController.navigate("settings/player/sponsorblock") },
                        isExpressive = true,
                        descriptionBelow = true
                    ))
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.linear_scale),
                        title = { Text(stringResource(R.string.crossfade)) },
                        description = { Text(stringResource(R.string.crossfade_desc)) },
                        showBadge = true,
                        trailingContent = {
                            Switch(
                                checked = crossfadeEnabled,
                                onCheckedChange = {
                                    if (!crossfadeEnabled) {
                                        showCrossfadeBetaDialog = true
                                    } else {
                                        onCrossfadeEnabledChange(false)
                                    }
                                },
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (crossfadeEnabled) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = {
                            if (!crossfadeEnabled) {
                                showCrossfadeBetaDialog = true
                            } else {
                                onCrossfadeEnabledChange(false)
                            }
                        },
                        isExpressive = true,
                        descriptionBelow = true
                    ))
                    if (crossfadeEnabled) {
                        add(Material3SettingsItem(
                            icon = painterResource(R.drawable.timer),
                            title = { Text(stringResource(R.string.crossfade_duration)) },
                            description = {
                                Column {
                                    Text(pluralStringResource(R.plurals.seconds, crossfadeDuration.toInt(), crossfadeDuration.toInt()))
                                    Slider(
                                        value = crossfadeDuration,
                                        onValueChange = onCrossfadeDurationChange,
                                        valueRange = 1f..15f,
                                        steps = 14
                                    )
                                }
                            },
                            isExpressive = true,
                            descriptionBelow = true
                        ))
                        add(Material3SettingsItem(
                            icon = painterResource(R.drawable.linear_scale),
                            title = { Text(stringResource(R.string.crossfade_curve)) },
                            description = {
                                Column {
                                    Text(
                                        when (crossfadeCurve) {
                                            CrossfadeCurve.EQUAL_POWER -> stringResource(R.string.crossfade_curve_entry_equal_power)
                                            CrossfadeCurve.EASE_OUT_QUAD -> stringResource(R.string.crossfade_curve_entry_ease_out_quad)
                                            CrossfadeCurve.EASE_OUT_CUBIC -> stringResource(R.string.crossfade_curve_entry_ease_out_cubic)
                                            CrossfadeCurve.SMOOTHSTEP -> stringResource(R.string.crossfade_curve_entry_smoothstep)
                                        }
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    CrossfadeCurvePreview(
                                        curve = crossfadeCurve,
                                        durationSeconds = crossfadeDuration,
                                    )
                                }
                            },
                            onClick = { showCrossfadeCurveDialog = true },
                            isExpressive = true,
                            descriptionBelow = true
                        ))
                        add(Material3SettingsItem(
                            icon = painterResource(R.drawable.album),
                            title = { Text(stringResource(R.string.crossfade_gapless)) },
                            description = { Text(stringResource(R.string.crossfade_gapless_desc)) },
                            trailingContent = {
                                Switch(
                                    checked = crossfadeGapless,
                                    onCheckedChange = onCrossfadeGaplessChange,
                                    thumbContent = {
                                        Icon(
                                            painter = painterResource(
                                                id = if (crossfadeGapless) R.drawable.check else R.drawable.close
                                            ),
                                            contentDescription = null,
                                            modifier = Modifier.size(SwitchDefaults.IconSize)
                                        )
                                    }
                                )
                            },
                            onClick = { onCrossfadeGaplessChange(!crossfadeGapless) },
                            isExpressive = true,
                            descriptionBelow = true
                        ))
                        add(Material3SettingsItem(
                            icon = painterResource(R.drawable.fast_forward),
                            title = { Text(stringResource(R.string.crossfade_manual_skip)) },
                            description = { Text(stringResource(R.string.crossfade_manual_skip_desc)) },
                            trailingContent = {
                                Switch(
                                    checked = crossfadeManualSkip,
                                    onCheckedChange = onCrossfadeManualSkipChange,
                                    thumbContent = {
                                        Icon(
                                            painter = painterResource(
                                                id = if (crossfadeManualSkip) R.drawable.check else R.drawable.close
                                            ),
                                            contentDescription = null,
                                            modifier = Modifier.size(SwitchDefaults.IconSize)
                                        )
                                    }
                                )
                            },
                            onClick = { onCrossfadeManualSkipChange(!crossfadeManualSkip) },
                            isExpressive = true,
                            descriptionBelow = true
                        ))
                    }
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.fast_forward),
                        title = { Text(stringResource(R.string.skip_silence)) },
                        description = { Text(stringResource(R.string.skip_silence_desc)) },
                        trailingContent = {
                            Switch(
                                checked = skipSilence,
                                onCheckedChange = onSkipSilenceChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (skipSilence) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onSkipSilenceChange(!skipSilence) },
                        isExpressive = true,
                        descriptionBelow = true
                    ))
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.volume_up),
                        title = { Text(stringResource(R.string.audio_normalization)) },
                        trailingContent = {
                            Switch(
                                checked = audioNormalization,
                                onCheckedChange = onAudioNormalizationChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (audioNormalization) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onAudioNormalizationChange(!audioNormalization) },
                        isExpressive = true
                    ))
                    add(Material3SettingsItem(
                        icon = painterResource(R.drawable.graphic_eq),
                        title = { Text(stringResource(R.string.audio_offload)) },
                        description = {
                            Text(
                                if (crossfadeEnabled) stringResource(R.string.audio_offload_disabled_by_crossfade)
                                else stringResource(R.string.audio_offload_description)
                            )
                        },
                        trailingContent = {
                            Switch(
                                checked = if (crossfadeEnabled) false else audioOffload,
                                onCheckedChange = onAudioOffloadChange,
                                enabled = !crossfadeEnabled,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (!crossfadeEnabled && audioOffload) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { if (!crossfadeEnabled) onAudioOffloadChange(!audioOffload) },
                        isExpressive = true,
                        descriptionBelow = true
                    ))
                }
            )

            Spacer(modifier = Modifier.height(27.dp))

            Material3SettingsGroup(
                title = stringResource(R.string.queue),
                items = listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.skip_next),
                        title = { Text(stringResource(R.string.auto_skip_next_on_error)) },
                        description = { Text(stringResource(R.string.auto_skip_next_on_error_desc)) },
                        trailingContent = {
                            Switch(
                                checked = autoSkipNextOnError,
                                onCheckedChange = onAutoSkipNextOnErrorChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (autoSkipNextOnError) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onAutoSkipNextOnErrorChange(!autoSkipNextOnError) },
                        isExpressive = true,
                        descriptionBelow = true
                    )
                )
            )

            Spacer(modifier = Modifier.height(27.dp))

            Material3SettingsGroup(
                title = stringResource(R.string.misc),
                items = listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.clear_all),
                        title = { Text(stringResource(R.string.stop_music_on_task_clear)) },
                        trailingContent = {
                            Switch(
                                checked = stopMusicOnTaskClear,
                                onCheckedChange = onStopMusicOnTaskClearChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (stopMusicOnTaskClear) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onStopMusicOnTaskClearChange(!stopMusicOnTaskClear) },
                        isExpressive = true
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.volume_off_pause),
                        title = { Text(stringResource(R.string.pause_music_when_media_is_muted)) },
                        trailingContent = {
                            Switch(
                                checked = pauseOnMute,
                                onCheckedChange = onPauseOnMuteChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (pauseOnMute) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onPauseOnMuteChange(!pauseOnMute) },
                        isExpressive = true
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.bluetooth),
                        title = { Text(stringResource(R.string.resume_on_bluetooth_connect)) },
                        trailingContent = {
                            Switch(
                                checked = resumeOnBluetoothConnect,
                                onCheckedChange = onResumeOnBluetoothConnectChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(
                                            id = if (resumeOnBluetoothConnect) R.drawable.check else R.drawable.close
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize)
                                    )
                                }
                            )
                        },
                        onClick = { onResumeOnBluetoothConnectChange(!resumeOnBluetoothConnect) },
                        isExpressive = true
                    )
                )
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
