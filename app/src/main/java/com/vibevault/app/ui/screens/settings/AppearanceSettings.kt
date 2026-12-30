/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.ui.screens.settings

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BlurOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.vibevault.app.R
import com.vibevault.app.constants.AnimatedCoverArtKey
import com.vibevault.app.constants.AppleMusicLyricsBlurKey
import com.vibevault.app.constants.DynamicThemeKey
import com.vibevault.app.constants.EnableHighRefreshRateKey
import com.vibevault.app.constants.FloatingNavBarKey
import com.vibevault.app.constants.HomeLayoutMode
import com.vibevault.app.constants.HomeLayoutModeKey
import com.vibevault.app.constants.LiquidGlassKey
import com.vibevault.app.constants.ListenTogetherInTopBarKey
import com.vibevault.app.constants.MiniPlayerBackgroundStyleKey
import com.vibevault.app.constants.ObsidianLyricsStyle
import com.vibevault.app.constants.ObsidianLyricsStyleKey
import com.vibevault.app.constants.PlayerBackgroundStyle
import com.vibevault.app.constants.PlayerBackgroundStyleKey
import com.vibevault.app.constants.ReduceDynamicBlurKey
import com.vibevault.app.constants.SelectedThemeColorKey
import com.vibevault.app.constants.SliderStyle
import com.vibevault.app.constants.SliderStyleKey
import com.vibevault.app.constants.SquigglySliderKey
import com.vibevault.app.constants.SwipeSensitivityKey
import com.vibevault.app.constants.TrackTransitionStyle
import com.vibevault.app.constants.TrackTransitionStyleKey
import com.vibevault.app.constants.UseMinimalisticPlayerDesignKey
import com.vibevault.app.constants.UseNewPlayerDesignKey
import com.vibevault.app.ui.components.DefaultDialog
import com.vibevault.app.ui.components.EnumDialog
import com.vibevault.app.ui.components.LocalBottomBarPadding
import com.vibevault.app.ui.components.Material3SettingsGroup
import com.vibevault.app.ui.components.Material3SettingsItem
import com.vibevault.app.ui.components.ObsidianSlider
import com.vibevault.app.ui.components.PlayerSliderTrack
import com.vibevault.app.ui.components.SettingsSwitch
import com.vibevault.app.ui.components.SquigglySlider
import com.vibevault.app.ui.components.WavySlider
import com.vibevault.app.ui.theme.DefaultThemeColor
import com.vibevault.app.ui.theme.PlayerSliderColors
import com.vibevault.app.utils.rememberEnumPreference
import com.vibevault.app.utils.rememberPreference
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceSettings(
    navController: NavController,
    scrollBehavior: TopAppBarScrollBehavior,
    activity: Activity,
    snackbarHostState: SnackbarHostState,
) {
    val (dynamicTheme, onDynamicThemeChange) = rememberPreference(
        DynamicThemeKey,
        defaultValue = true
    )
    val (enableHighRefreshRate, onEnableHighRefreshRateChange) = rememberPreference(
        EnableHighRefreshRateKey,
        defaultValue = true
    )
    val (selectedThemeColorInt) = rememberPreference(
        SelectedThemeColorKey,
        defaultValue = 0xFF1E88E5.toInt()
    )
    val isUsingCustomColor = selectedThemeColorInt != DefaultThemeColor.toArgb()

    val (reduceDynamicBlur, onReduceDynamicBlurChange) = rememberPreference(
        ReduceDynamicBlurKey,
        defaultValue = false
    )

    val (useNewPlayerDesign, onUseNewPlayerDesignChange) = rememberPreference(
        UseNewPlayerDesignKey,
        defaultValue = true
    )
    val (useMinimalisticPlayerDesign, onUseMinimalisticPlayerDesignChange) = rememberPreference(
        UseMinimalisticPlayerDesignKey,
        defaultValue = false
    )

    val toggleNewPlayerDesign: (Boolean) -> Unit = { enabled ->
        onUseNewPlayerDesignChange(enabled)
        if (enabled) {
            onUseMinimalisticPlayerDesignChange(false)
        }
    }

    val toggleMinimalisticPlayerDesign: (Boolean) -> Unit = { enabled ->
        onUseMinimalisticPlayerDesignChange(enabled)
        if (enabled) {
            onUseNewPlayerDesignChange(false)
        }
    }

    val (homeLayoutModeValue, onHomeLayoutModeChange) = rememberPreference(
        HomeLayoutModeKey,
        defaultValue = HomeLayoutMode.REFINED.value
    )
    val isSpotifyHomeEnabled = HomeLayoutMode.fromValue(homeLayoutModeValue) == HomeLayoutMode.SPOTIFY
    val (liquidGlassEnabled, onLiquidGlassChange) = rememberPreference(
        LiquidGlassKey,
        defaultValue = true
    )
    val (animatedCoverArt, onAnimatedCoverArtChange) = rememberPreference(
        AnimatedCoverArtKey,
        defaultValue = true
    )
    val (trackTransitionStyle, onTrackTransitionStyleChange) = rememberEnumPreference(
        TrackTransitionStyleKey,
        defaultValue = TrackTransitionStyle.SKETCH
    )
    val (playerBackground, onPlayerBackgroundChange) = rememberEnumPreference(
        PlayerBackgroundStyleKey,
        defaultValue = PlayerBackgroundStyle.LIVE_MESH,
    )
    val (miniPlayerBackground, onMiniPlayerBackgroundChange) = rememberEnumPreference(
        MiniPlayerBackgroundStyleKey,
        defaultValue = PlayerBackgroundStyle.GLOW_ANIMATED,
    )
    val (sliderStyle, onSliderStyleChange) = rememberEnumPreference(
        SliderStyleKey,
        defaultValue = SliderStyle.WAVY
    )
    val (squigglySlider, onSquigglySliderChange) = rememberPreference(
        SquigglySliderKey,
        defaultValue = false
    )
    val (swipeSensitivity, onSwipeSensitivityChange) = rememberPreference(
        SwipeSensitivityKey,
        defaultValue = 0.73f
    )

    val (obsidianLyricsStyle, onObsidianLyricsStyleChange) = rememberEnumPreference(
        ObsidianLyricsStyleKey,
        defaultValue = ObsidianLyricsStyle.OBSIDIAN
    )
    val (appleMusicLyricsBlur, onAppleMusicLyricsBlurChange) = rememberPreference(
        AppleMusicLyricsBlurKey,
        defaultValue = true
    )

    val (floatingNavBar, onFloatingNavBarChange) = rememberPreference(
        FloatingNavBarKey,
        defaultValue = false
    )
    val (listenTogetherInTopBar, onListenTogetherInTopBarChange) = rememberPreference(
        ListenTogetherInTopBarKey,
        defaultValue = true
    )

    var showPlayerBackgroundDialog by rememberSaveable { mutableStateOf(false) }
    var showMiniPlayerBackgroundDialog by rememberSaveable { mutableStateOf(false) }
    var showTrackTransitionDialog by rememberSaveable { mutableStateOf(false) }
    var showSliderOptionDialog by rememberSaveable { mutableStateOf(false) }
    var showSensitivityDialog by rememberSaveable { mutableStateOf(false) }
    var showObsidianLyricsStyleDialog by rememberSaveable { mutableStateOf(false) }

    if (showObsidianLyricsStyleDialog) {
        EnumDialog(
            onDismiss = { showObsidianLyricsStyleDialog = false },
            onSelect = {
                onObsidianLyricsStyleChange(it)
                showObsidianLyricsStyleDialog = false
            },
            title = stringResource(R.string.lyrics_animation_style),
            current = obsidianLyricsStyle,
            values = ObsidianLyricsStyle.entries,
            valueText = { it.label }
        )
    }

    if (showPlayerBackgroundDialog) {
        EnumDialog(
            onDismiss = { showPlayerBackgroundDialog = false },
            onSelect = {
                onPlayerBackgroundChange(it)
                showPlayerBackgroundDialog = false
            },
            title = stringResource(R.string.player_background_style),
            current = playerBackground,
            values = PlayerBackgroundStyle.entries,
            valueText = { playerBackgroundLabel(it) }
        )
    }

    if (showMiniPlayerBackgroundDialog) {
        EnumDialog(
            onDismiss = { showMiniPlayerBackgroundDialog = false },
            onSelect = {
                onMiniPlayerBackgroundChange(it)
                showMiniPlayerBackgroundDialog = false
            },
            title = stringResource(R.string.miniplayer_background_style),
            current = miniPlayerBackground,
            values = PlayerBackgroundStyle.entries,
            valueText = { playerBackgroundLabel(it) }
        )
    }

    if (showTrackTransitionDialog) {
        EnumDialog(
            onDismiss = { showTrackTransitionDialog = false },
            onSelect = {
                onTrackTransitionStyleChange(it)
                showTrackTransitionDialog = false
            },
            title = stringResource(R.string.track_transition),
            current = trackTransitionStyle,
            values = TrackTransitionStyle.entries,
            valueText = { it.label }
        )
    }

    if (showSliderOptionDialog) {
        DefaultDialog(
            buttons = {
                TextButton(onClick = { showSliderOptionDialog = false }) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            },
            onDismiss = { showSliderOptionDialog = false }
        ) {
            val sliderPreviewColors = PlayerSliderColors.getSliderColors(
                MaterialTheme.colorScheme.primary,
                PlayerBackgroundStyle.DEFAULT,
                isSystemInDarkTheme()
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .aspectRatio(1f)
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(
                                1.dp,
                                if (sliderStyle == SliderStyle.DEFAULT && !squigglySlider) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(16.dp)
                            )
                            .clickable {
                                onSliderStyleChange(SliderStyle.DEFAULT)
                                onSquigglySliderChange(false)
                                showSliderOptionDialog = false
                            }
                            .padding(12.dp)
                    ) {
                        Slider(
                            value = 0.35f,
                            valueRange = 0f..1f,
                            onValueChange = {},
                            colors = sliderPreviewColors,
                            enabled = false,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.default_),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .aspectRatio(1f)
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(
                                1.dp,
                                if (sliderStyle == SliderStyle.WAVY && !squigglySlider) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(16.dp)
                            )
                            .clickable {
                                onSliderStyleChange(SliderStyle.WAVY)
                                onSquigglySliderChange(false)
                                showSliderOptionDialog = false
                            }
                            .padding(12.dp)
                    ) {
                        WavySlider(
                            value = 0.5f,
                            valueRange = 0f..1f,
                            onValueChange = {},
                            colors = sliderPreviewColors,
                            modifier = Modifier.weight(1f),
                            isPlaying = true,
                            enabled = false
                        )
                        Text(
                            text = stringResource(R.string.wavy),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .aspectRatio(1f)
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(
                                1.dp,
                                if (sliderStyle == SliderStyle.SLIM) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(16.dp)
                            )
                            .clickable {
                                onSliderStyleChange(SliderStyle.SLIM)
                                onSquigglySliderChange(false)
                                showSliderOptionDialog = false
                            }
                            .padding(12.dp)
                    ) {
                        Slider(
                            value = 0.65f,
                            valueRange = 0f..1f,
                            onValueChange = {},
                            thumb = { Spacer(modifier = Modifier.size(0.dp)) },
                            track = { sliderState ->
                                PlayerSliderTrack(
                                    sliderState = sliderState,
                                    colors = sliderPreviewColors
                                )
                            },
                            colors = sliderPreviewColors,
                            enabled = false,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.slim),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .aspectRatio(1f)
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(
                                1.dp,
                                if (sliderStyle == SliderStyle.WAVY && squigglySlider) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(16.dp)
                            )
                            .clickable {
                                onSliderStyleChange(SliderStyle.WAVY)
                                onSquigglySliderChange(true)
                                showSliderOptionDialog = false
                            }
                            .padding(12.dp)
                    ) {
                        SquigglySlider(
                            value = 0.5f,
                            valueRange = 0f..1f,
                            onValueChange = {},
                            modifier = Modifier.weight(1f),
                            enabled = false,
                            colors = sliderPreviewColors,
                            isPlaying = true,
                        )
                        Text(
                            text = stringResource(R.string.squiggly),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .aspectRatio(1f)
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(
                                1.dp,
                                if (sliderStyle == SliderStyle.OBSIDIAN) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(16.dp)
                            )
                            .clickable {
                                onSliderStyleChange(SliderStyle.OBSIDIAN)
                                onSquigglySliderChange(false)
                                showSliderOptionDialog = false
                            }
                            .padding(12.dp)
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            ObsidianSlider(
                                value = 0.6f,
                                onValueChange = {},
                                enabled = false,
                                activeColor = MaterialTheme.colorScheme.primary,
                                inactiveColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                thumbColor = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = "Obsidian Glow",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }

    if (showSensitivityDialog) {
        var tempSensitivity by remember { mutableFloatStateOf(swipeSensitivity) }
        DefaultDialog(
            onDismiss = {
                tempSensitivity = swipeSensitivity
                showSensitivityDialog = false
            },
            buttons = {
                TextButton(onClick = { tempSensitivity = 0.73f }) {
                    Text(stringResource(R.string.reset))
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        tempSensitivity = swipeSensitivity
                        showSensitivityDialog = false
                    }
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
                TextButton(
                    onClick = {
                        onSwipeSensitivityChange(tempSensitivity)
                        showSensitivityDialog = false
                    }
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            }
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.swipe_sensitivity),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
                Text(
                    text = stringResource(R.string.sensitivity_percentage, (tempSensitivity * 100).roundToInt()),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(bottom = 16.dp)
                )
                Slider(
                    value = tempSensitivity,
                    onValueChange = { tempSensitivity = it },
                    valueRange = 0f..1f,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.appearance)) },
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = navController::navigateUp) {
                        Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding(),
                bottom = LocalBottomBarPadding.current + 16.dp
            ),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            item {
                Material3SettingsGroup(
                    title = stringResource(R.string.theme),
                    items = buildList {
                        add(
                            Material3SettingsItem(
                                icon = painterResource(R.drawable.palette),
                                title = { Text(stringResource(R.string.theme)) },
                                onClick = { navController.navigate("settings/appearance/theme") },
                                isExpressive = true
                            )
                        )
                        add(
                            Material3SettingsItem(
                                icon = painterResource(R.drawable.speed),
                                title = { Text(stringResource(R.string.enable_high_refresh_rate)) },
                                description = { Text(stringResource(R.string.enable_high_refresh_rate_desc)) },
                                trailingContent = {
                                    SettingsSwitch(
                                        checked = enableHighRefreshRate,
                                        onCheckedChange = onEnableHighRefreshRateChange
                                    )
                                },
                                onClick = { onEnableHighRefreshRateChange(!enableHighRefreshRate) },
                                isExpressive = true,
                                descriptionBelow = true
                            )
                        )
                        if (!isUsingCustomColor) {
                            add(
                                Material3SettingsItem(
                                    icon = painterResource(R.drawable.palette),
                                    title = { Text(stringResource(R.string.enable_dynamic_theme)) },
                                    trailingContent = {
                                        SettingsSwitch(
                                            checked = dynamicTheme,
                                            onCheckedChange = onDynamicThemeChange
                                        )
                                    },
                                    onClick = { onDynamicThemeChange(!dynamicTheme) },
                                    isExpressive = true
                                )
                            )
                        }
                        add(
                            Material3SettingsItem(
                                leadingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.BlurOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp)
                                    )
                                },
                                title = { Text(stringResource(R.string.reduce_dynamic_blur)) },
                                description = { Text(stringResource(R.string.reduce_dynamic_blur_subtitle)) },
                                trailingContent = {
                                    SettingsSwitch(
                                        checked = reduceDynamicBlur,
                                        onCheckedChange = onReduceDynamicBlurChange
                                    )
                                },
                                onClick = { onReduceDynamicBlurChange(!reduceDynamicBlur) },
                                isExpressive = true,
                                descriptionBelow = true
                            )
                        )
                    }
                )

                Spacer(modifier = Modifier.height(27.dp))

                Material3SettingsGroup(
                    title = stringResource(id = R.string.mini_player),
                    items = listOf(
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.palette),
                            title = { Text(stringResource(R.string.miniplayer_background_style)) },
                            description = {
                                Text(playerBackgroundLabel(miniPlayerBackground))
                            },
                            onClick = { showMiniPlayerBackgroundDialog = true },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.tune),
                            title = { Text(stringResource(R.string.swipe_sensitivity)) },
                            description = {
                                Text(
                                    stringResource(
                                        R.string.sensitivity_percentage,
                                        (swipeSensitivity * 100).roundToInt()
                                    )
                                )
                            },
                            onClick = { showSensitivityDialog = true },
                            isExpressive = true
                        )
                    )
                )

                Spacer(modifier = Modifier.height(27.dp))

                Material3SettingsGroup(
                    title = stringResource(R.string.player),
                    items = listOf(
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.home_outlined),
                            title = { Text("Spotify home screen") },
                            trailingContent = {
                                SettingsSwitch(
                                    checked = isSpotifyHomeEnabled,
                                    onCheckedChange = { enabled ->
                                        onHomeLayoutModeChange(
                                            if (enabled) HomeLayoutMode.SPOTIFY.value else HomeLayoutMode.REFINED.value
                                        )
                                    }
                                )
                            },
                            onClick = {
                                onHomeLayoutModeChange(
                                    if (isSpotifyHomeEnabled) HomeLayoutMode.REFINED.value else HomeLayoutMode.SPOTIFY.value
                                )
                            },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.palette),
                            title = { Text("Liquid Glass") },
                            enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !com.vibevault.app.ui.theme.rememberReduceMotion(),
                            trailingContent = {
                                val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !com.vibevault.app.ui.theme.rememberReduceMotion()
                                SettingsSwitch(
                                    checked = liquidGlassEnabled && supported,
                                    enabled = supported,
                                    onCheckedChange = onLiquidGlassChange
                                )
                            },
                            onClick = { onLiquidGlassChange(!liquidGlassEnabled) },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.palette),
                            title = { Text(stringResource(R.string.new_player_design)) },
                            trailingContent = {
                                SettingsSwitch(
                                    checked = useNewPlayerDesign,
                                    onCheckedChange = toggleNewPlayerDesign
                                )
                            },
                            onClick = { toggleNewPlayerDesign(!useNewPlayerDesign) },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.palette),
                            title = { Text(stringResource(R.string.minimalistic_player_design)) },
                            description = { Text(stringResource(R.string.minimalistic_player_design_desc)) },
                            trailingContent = {
                                SettingsSwitch(
                                    checked = useMinimalisticPlayerDesign,
                                    onCheckedChange = toggleMinimalisticPlayerDesign
                                )
                            },
                            onClick = { toggleMinimalisticPlayerDesign(!useMinimalisticPlayerDesign) },
                            isExpressive = true,
                            descriptionBelow = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.gradient),
                            title = { Text(stringResource(R.string.player_background_style)) },
                            description = {
                                Text(playerBackgroundLabel(playerBackground))
                            },
                            onClick = { showPlayerBackgroundDialog = true },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.image),
                            title = { Text(stringResource(R.string.animated_cover_art)) },
                            description = { Text(stringResource(R.string.animated_cover_art_desc)) },
                            trailingContent = {
                                SettingsSwitch(
                                    checked = animatedCoverArt,
                                    onCheckedChange = onAnimatedCoverArtChange
                                )
                            },
                            onClick = { onAnimatedCoverArtChange(!animatedCoverArt) },
                            isExpressive = true,
                            descriptionBelow = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.shuffle),
                            title = { Text(stringResource(R.string.track_transition)) },
                            description = { Text(trackTransitionStyle.label) },
                            onClick = { showTrackTransitionDialog = true },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.sliders),
                            title = { Text(stringResource(R.string.player_slider_style)) },
                            description = {
                                Text(
                                    when (sliderStyle) {
                                        SliderStyle.DEFAULT -> stringResource(R.string.default_)
                                        SliderStyle.WAVY -> if (squigglySlider) stringResource(R.string.squiggly) else stringResource(R.string.wavy)
                                        SliderStyle.SLIM -> stringResource(R.string.slim)
                                        SliderStyle.OBSIDIAN -> "Obsidian Glow"
                                    }
                                )
                            },
                            onClick = { showSliderOptionDialog = true },
                            isExpressive = true
                        )
                    )
                )

                Spacer(modifier = Modifier.height(27.dp))

                Material3SettingsGroup(
                    title = stringResource(R.string.lyrics),
                    items = listOf(
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.lyrics),
                            title = { Text(stringResource(R.string.lyrics_animation_style)) },
                            description = { Text(obsidianLyricsStyle.label) },
                            onClick = { showObsidianLyricsStyleDialog = true },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.lyrics),
                            title = { Text(stringResource(R.string.apple_music_lyrics_blur)) },
                            trailingContent = {
                                SettingsSwitch(
                                    checked = appleMusicLyricsBlur,
                                    onCheckedChange = onAppleMusicLyricsBlurChange
                                )
                            },
                            onClick = { onAppleMusicLyricsBlurChange(!appleMusicLyricsBlur) },
                            isExpressive = true
                        )
                    )
                )

                Spacer(modifier = Modifier.height(27.dp))

                Material3SettingsGroup(
                    title = stringResource(R.string.misc),
                    items = listOf(
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.nav_bar),
                            title = { Text(stringResource(R.string.floating_navbar)) },
                            trailingContent = {
                                SettingsSwitch(
                                    checked = floatingNavBar,
                                    onCheckedChange = onFloatingNavBarChange
                                )
                            },
                            onClick = { onFloatingNavBarChange(!floatingNavBar) },
                            isExpressive = true
                        ),
                        Material3SettingsItem(
                            icon = painterResource(R.drawable.group),
                            title = { Text(stringResource(R.string.listen_together_in_top_bar)) },
                            trailingContent = {
                                SettingsSwitch(
                                    checked = listenTogetherInTopBar,
                                    onCheckedChange = onListenTogetherInTopBarChange
                                )
                            },
                            onClick = { onListenTogetherInTopBarChange(!listenTogetherInTopBar) },
                            isExpressive = true
                        )
                    )
                )
            }
        }
    }
}

@Composable
private fun playerBackgroundLabel(style: PlayerBackgroundStyle): String = stringResource(
    when (style) {
        PlayerBackgroundStyle.DEFAULT -> R.string.follow_theme
        PlayerBackgroundStyle.GLOW_ANIMATED -> R.string.glow_animated
        PlayerBackgroundStyle.LIVE_MESH -> R.string.live_mesh
    }
)

enum class DarkMode {
    ON,
    OFF,
    AUTO,
}

enum class NavigationTab {
    HOME,
    SEARCH,
    LIBRARY,
}

enum class LyricsPosition {
    LEFT,
    CENTER,
    RIGHT,
}

enum class PlayerTextAlignment {
    SIDED,
    CENTER,
}
