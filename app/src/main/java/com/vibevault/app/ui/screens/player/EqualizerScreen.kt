// Look adapted from Obsidian Music (features/equalizer/EqualizerScreen.kt), GPL-3.0. The sound settings are VibeVault's own.
package com.vibevault.app.ui.screens.player

import android.content.Intent
import android.media.audiofx.AudioEffect
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vibevault.app.player.audio.AudioEffectManager
import com.vibevault.app.ui.components.DefaultDialog
import com.vibevault.app.ui.obsidian.LiquidPopup
import com.vibevault.app.ui.obsidian.LiquidPopupState
import dev.chrisbanes.haze.HazeState
import java.util.Locale
import kotlin.math.round

private val CardColor = Color.White.copy(alpha = 0.07f)
private val LabelColor = Color(0xFFD1D5DB)
private val HintColor = Color(0xFF9E9EA7)
private val CurveColor = Color(0xFF60A5FA)
private val BandFill = Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0.55f)))

private const val MAX_BAND_DB = 10f
private val BandLabels = listOf("31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")

private val Presets = listOf(
    "Flat" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    "Bass Boost" to listOf(10.0f, 8.0f, 5.0f, 2.0f, 0f, -1.0f, 0f, 2.0f, 4.0f, 6.0f),
    "Rock" to listOf(6.0f, 4.4f, 3.0f, 1.0f, -2.0f, 2.4f, 4.0f, 5.0f, 6.4f, 7.6f),
    "Electronic" to listOf(7.0f, 5.6f, 2.4f, -1.0f, -3.0f, 1.0f, 3.6f, 6.0f, 8.0f, 10.0f),
    "Pop" to listOf(-3.0f, 0f, 2.0f, 3.6f, 5.0f, 4.4f, 3.0f, 1.6f, -1.0f, -2.4f),
    "Vocal Boost" to listOf(-5.0f, -3.0f, 0f, 4.0f, 8.0f, 7.6f, 4.0f, 2.4f, 0f, -2.4f),
    "Pure Clarity" to listOf(2.0f, 1.0f, -1.6f, -3.0f, -1.0f, 3.0f, 5.0f, 4.0f, 3.0f, 2.0f),
    "Soft Bass" to listOf(4.0f, 3.6f, 2.8f, 1.6f, 0.6f, 0.4f, 1.2f, 1.8f, 2.2f, 2.6f),
    "Acoustic" to listOf(-1.0f, 1.0f, 2.4f, 1.0f, -1.0f, 2.0f, 3.0f, 4.4f, 3.6f, 2.0f),
    "Spatial" to listOf(4.0f, 2.0f, 0f, -3.0f, -4.0f, -2.0f, 1.0f, 3.0f, 6.0f, 8.0f),
    "Jazz" to listOf(3.0f, 2.0f, 1.2f, 2.8f, 4.0f, 3.6f, 2.4f, 3.6f, 4.4f, 4.0f)
)

private class ReverbPreset(
    val name: String,
    val damp: Float,
    val filter: Float,
    val fade: Float,
    val preDelay: Float,
    val preDelayMix: Float,
    val size: Float,
    val mix: Float
)

private val ReverbPresets = listOf(
    ReverbPreset("Studio Room", damp = 0.30f, filter = 0.10f, fade = 0.20f, preDelay = 0.15f, preDelayMix = 0.20f, size = 0.30f, mix = 0.25f),
    ReverbPreset("Living Room", damp = 0.50f, filter = 0.25f, fade = 0.35f, preDelay = 0.25f, preDelayMix = 0.25f, size = 0.45f, mix = 0.35f),
    ReverbPreset("Concert Hall", damp = 0.35f, filter = 0.15f, fade = 0.65f, preDelay = 0.45f, preDelayMix = 0.35f, size = 0.75f, mix = 0.45f),
    ReverbPreset("Cathedral", damp = 0.20f, filter = 0.08f, fade = 0.85f, preDelay = 0.65f, preDelayMix = 0.50f, size = 0.95f, mix = 0.55f),
    ReverbPreset("Plate Reverb", damp = 0.15f, filter = 0.05f, fade = 0.50f, preDelay = 0.10f, preDelayMix = 0.15f, size = 0.65f, mix = 0.40f),
    ReverbPreset("Ambient Space", damp = 0.25f, filter = 0.18f, fade = 0.90f, preDelay = 0.55f, preDelayMix = 0.40f, size = 0.88f, mix = 0.60f),
    ReverbPreset("Small Club", damp = 0.45f, filter = 0.20f, fade = 0.30f, preDelay = 0.20f, preDelayMix = 0.30f, size = 0.40f, mix = 0.30f),
    ReverbPreset("Subtle Presence", damp = 0.35f, filter = 0.15f, fade = 0.20f, preDelay = 0.10f, preDelayMix = 0.15f, size = 0.25f, mix = 0.15f)
)

/** The equalizer as a glass panel over the player, like the options menu and the queue. */
@Composable
fun EqualizerPanel(
    visible: Boolean,
    popup: LiquidPopupState,
    hazeState: HazeState,
    triggerIcon: ImageVector,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var confirmReset by remember { mutableStateOf(false) }

    LiquidPopup(
        visible = visible,
        state = popup,
        name = "Equalizer",
        hazeState = hazeState,
        onDismissRequest = onDismiss,
        triggerIcon = { Icon(triggerIcon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)) },
        modifier = Modifier.fillMaxWidth(0.9f).fillMaxHeight(0.85f)
    ) {
        LaunchedEffect(Unit) { AudioEffectManager.init(context.applicationContext) }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Header(onDismiss)
            Column(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                EqualizerCards()
                StereoCard()
                TempoAndVolumeCard()
                ReverbCard()
                EqCard {
                    TextButton(
                        onClick = {
                            val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                            runCatching { context.startActivity(intent) }.onFailure {
                                Toast.makeText(context, "System equalizer not available", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Open system equalizer", color = Color.White) }
                    TextButton(onClick = { confirmReset = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Reset all", color = Color(0xFFF87171), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (confirmReset) {
        DefaultDialog(
            onDismiss = { confirmReset = false },
            title = { Text("Reset all?") },
            buttons = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
                TextButton(onClick = {
                    AudioEffectManager.resetAll()
                    confirmReset = false
                }) { Text("Reset") }
            }
        ) {
            Text("The equalizer and every effect in this panel go back to their defaults.")
        }
    }
}

@Composable
private fun Header(onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Equalizer",
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        IconButton(onClick = onClose) {
            Box(Modifier.size(34.dp).background(Color.White.copy(alpha = 0.09f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = LabelColor, modifier = Modifier.size(18.dp))
            }
        }
    }
    Spacer(Modifier.height(10.dp))
}

/** The master switch and what it turns off: presets, curve, bands, tone and preamp. The limiter keeps working without it. */
@Composable
private fun EqualizerCards() {
    val enabled by AudioEffectManager.eqEnabled.collectAsStateWithLifecycle()
    val gains by AudioEffectManager.bandGains.collectAsStateWithLifecycle()
    val preset by AudioEffectManager.currentPreset.collectAsStateWithLifecycle()
    val tone by AudioEffectManager.toneEnabled.collectAsStateWithLifecycle()
    val bass by AudioEffectManager.bassLevel.collectAsStateWithLifecycle()
    val treble by AudioEffectManager.trebleLevel.collectAsStateWithLifecycle()
    val preamp by AudioEffectManager.preampGain.collectAsStateWithLifecycle()
    val limiter by AudioEffectManager.limiterEnabled.collectAsStateWithLifecycle()
    val alpha by animateFloatAsState(if (enabled) 1f else 0.42f, label = "EqualizerAlpha")

    EqCard {
        SwitchRow("Equalizer", if (enabled) "On • $preset" else "Off", enabled, AudioEffectManager::setEqEnabled)
    }

    Column(Modifier.alpha(alpha), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ChipRow(Presets.map { it.first }, selected = preset, enabled = enabled) { index ->
            AudioEffectManager.setPreset(Presets[index].first, Presets[index].second)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(CardColor)
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .padding(14.dp)
        ) { Curve(gains, if (enabled) CurveColor else Color(0xFF6B7280)) }
        EqCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardTitle("Bands", Modifier.weight(1f))
                TextButton(
                    onClick = { AudioEffectManager.setPreset(Presets[0].first, Presets[0].second) },
                    enabled = enabled
                ) { Text("Reset", color = HintColor, fontSize = 13.sp) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                BandLabels.forEachIndexed { index, label ->
                    Band(label, gains.getOrElse(index) { 0f }, enabled, Modifier.weight(1f)) {
                        AudioEffectManager.setBandGain(index, it)
                    }
                }
            }
        }
        EqCard {
            SwitchRow("Bass & Treble", null, tone, AudioEffectManager::setToneEnabled, enabled)
            // 40 % is where the bass is left as it is.
            EffectSlider("Bass", percent(bass), bass, 0f..100f, enabled && tone, AudioEffectManager::setBass)
            EffectSlider("Treble", percent(treble), treble, 0f..100f, enabled && tone, AudioEffectManager::setTreble)
        }
    }

    EqCard {
        EffectSlider("Preamp", "${decibels(preamp)} dB", preamp, -12f..12f, enabled, AudioEffectManager::setPreampGain)
        Spacer(Modifier.height(8.dp))
        SwitchRow("Limiter", "Keeps loud parts from distorting", limiter, AudioEffectManager::setLimiterEnabled)
    }
}

@Composable
private fun StereoCard() {
    val balance by AudioEffectManager.balance.collectAsStateWithLifecycle()
    val expand by AudioEffectManager.stereoExpand.collectAsStateWithLifecycle()
    val mono by AudioEffectManager.isMono.collectAsStateWithLifecycle()
    EqCard {
        CardTitle("Stereo")
        Spacer(Modifier.height(8.dp))
        val side = round(balance * 100).toInt()
        val place = if (side == 0) "Center" else if (side < 0) "Left ${-side}%" else "Right $side%"
        EffectSlider("Balance", place, balance, -1f..1f) { AudioEffectManager.setBalance(round(it * 20) / 20) }
        EffectSlider("Stereo Expand", percent(expand), expand, 0f..100f, onChange = AudioEffectManager::setStereoExpand)
        Spacer(Modifier.height(8.dp))
        SwitchRow("Mono", "The same sound on both sides", mono, AudioEffectManager::setMono)
    }
}

@Composable
private fun TempoAndVolumeCard() {
    val tempo by AudioEffectManager.tempo.collectAsStateWithLifecycle()
    val volume by AudioEffectManager.volumeLevel.collectAsStateWithLifecycle()
    EqCard {
        CardTitle("Tempo & Volume")
        Spacer(Modifier.height(8.dp))
        EffectSlider("Tempo", String.format(Locale.getDefault(), "%.2fx", tempo), tempo, 0.5f..2f) {
            AudioEffectManager.setTempo(round(it * 20) / 20)
        }
        EffectSlider("Volume", percent(volume), volume, 0f..100f, onChange = AudioEffectManager::setVolume)
    }
}

@Composable
private fun ReverbCard() {
    val enabled by AudioEffectManager.reverbEnabled.collectAsStateWithLifecycle()
    val preset by AudioEffectManager.reverbPreset.collectAsStateWithLifecycle()
    EqCard {
        SwitchRow("Reverb", if (enabled) "On • $preset" else "Off", enabled, AudioEffectManager::setReverbEnabled)
        AnimatedVisibility(enabled) {
            val mix by AudioEffectManager.reverbMix.collectAsStateWithLifecycle()
            val size by AudioEffectManager.reverbSize.collectAsStateWithLifecycle()
            val damp by AudioEffectManager.reverbDamp.collectAsStateWithLifecycle()
            val filter by AudioEffectManager.reverbFilter.collectAsStateWithLifecycle()
            val fade by AudioEffectManager.reverbFade.collectAsStateWithLifecycle()
            val preDelay by AudioEffectManager.reverbPreDelay.collectAsStateWithLifecycle()
            val preDelayMix by AudioEffectManager.reverbPreDelayMix.collectAsStateWithLifecycle()
            Column {
                Spacer(Modifier.height(12.dp))
                ChipRow(ReverbPresets.map { it.name }, selected = preset) { index ->
                    val p = ReverbPresets[index]
                    AudioEffectManager.setReverbPreset(p.name, p.damp, p.filter, p.fade, p.preDelay, p.preDelayMix, p.size, p.mix)
                }
                Spacer(Modifier.height(12.dp))
                EffectSlider("Mix", percent(mix * 100), mix, 0f..1f, onChange = AudioEffectManager::setReverbMix)
                EffectSlider("Size", percent(size * 100), size, 0f..1f, onChange = AudioEffectManager::setReverbSize)
                EffectSlider("Damp", percent(damp * 100), damp, 0f..1f, onChange = AudioEffectManager::setReverbDamp)
                EffectSlider("Filter", percent(filter * 100), filter, 0f..1f, onChange = AudioEffectManager::setReverbFilter)
                EffectSlider("Fade", percent(fade * 100), fade, 0f..1f, onChange = AudioEffectManager::setReverbFade)
                EffectSlider("Pre-delay", percent(preDelay * 100), preDelay, 0f..1f, onChange = AudioEffectManager::setReverbPreDelay)
                EffectSlider("Pre-delay mix", percent(preDelayMix * 100), preDelayMix, 0f..1f, onChange = AudioEffectManager::setReverbPreDelayMix)
            }
        }
    }
}

@Composable
private fun EqCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(CardColor, RoundedCornerShape(20.dp))
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
            .padding(12.dp),
        content = content
    )
}

@Composable
private fun CardTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = modifier)
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            CardTitle(title)
            if (subtitle != null) Text(subtitle, color = HintColor, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = Color.White,
                uncheckedThumbColor = HintColor,
                uncheckedTrackColor = Color.White.copy(alpha = 0.1f),
                uncheckedBorderColor = Color.White.copy(alpha = 0.2f)
            )
        )
    }
}

@Composable
private fun ChipRow(names: List<String>, selected: String, enabled: Boolean = true, onSelect: (Int) -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = names.indexOf(selected).coerceAtLeast(0))
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(names.indices.toList()) { index ->
            val isSelected = names[index] == selected
            val shape = RoundedCornerShape(12.dp)
            Text(
                names[index],
                color = if (isSelected) Color.Black else Color.White,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier
                    .clip(shape)
                    .background(if (isSelected) Color.White else Color.White.copy(alpha = 0.09f))
                    .border(1.dp, Color.White.copy(alpha = 0.1f), shape)
                    .selectable(isSelected, enabled = enabled, role = Role.RadioButton) { onSelect(index) }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun EffectSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean = true,
    onChange: (Float) -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = if (enabled) LabelColor else Color(0xFF6B7280), fontSize = 13.sp)
        Text(valueText, color = if (enabled) Color.White else Color(0xFF6B7280), fontSize = 13.sp)
    }
    Slider(
        value = value,
        onValueChange = onChange,
        valueRange = range,
        enabled = enabled,
        colors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = Color.White,
            inactiveTrackColor = Color.White.copy(alpha = 0.2f),
            disabledThumbColor = Color(0xFF4B5563),
            disabledActiveTrackColor = Color(0xFF4B5563),
            disabledInactiveTrackColor = Color.White.copy(alpha = 0.1f)
        ),
        modifier = Modifier.semantics {
            contentDescription = label
            stateDescription = valueText
        }
    )
}

/** One band: tap or drag to set it, tap twice for 0 dB. */
@Composable
private fun Band(label: String, gain: Float, enabled: Boolean, modifier: Modifier, onChange: (Float) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val currentGain by rememberUpdatedState(gain)
    val change by rememberUpdatedState { raw: Float ->
        val snapped = (round(raw * 2) / 2).coerceIn(-MAX_BAND_DB, MAX_BAND_DB)
        if (snapped != currentGain) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onChange(snapped)
        }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(decibels(gain), color = if (gain != 0f) Color.White else Color.Gray, fontSize = 10.sp, maxLines = 1, softWrap = false)
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.1f))
                .semantics {
                    contentDescription = "$label hertz"
                    stateDescription = "${decibels(gain)} decibels"
                    progressBarRangeInfo = ProgressBarRangeInfo(gain, -MAX_BAND_DB..MAX_BAND_DB)
                    if (enabled) setProgress { change(it); true } else disabled()
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(onDoubleTap = { change(0f) }, onTap = { change(gainAt(it.y, size.height)) })
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectVerticalDragGestures { pointer, _ ->
                        pointer.consume()
                        change(gainAt(pointer.position.y, size.height))
                    }
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(((gain + MAX_BAND_DB) / (2 * MAX_BAND_DB)).coerceIn(0f, 1f))
                    .background(BandFill)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = LabelColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

private fun gainAt(y: Float, height: Int) = MAX_BAND_DB - y / height.coerceAtLeast(1) * 2 * MAX_BAND_DB

@Composable
private fun Curve(gains: List<Float>, color: Color) {
    Canvas(Modifier.fillMaxSize()) {
        val middle = size.height / 2
        val perDb = (middle - 4.dp.toPx()) / MAX_BAND_DB
        for (db in listOf(-5f, 0f, 5f)) {
            val y = middle - db * perDb
            drawLine(Color.White.copy(alpha = if (db == 0f) 0.15f else 0.06f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        if (gains.size < 2) return@Canvas
        val points = gains.mapIndexed { i, gain -> Offset(size.width * i / gains.lastIndex, middle - gain * perDb) }
        val line = Path().apply {
            moveTo(points[0].x, points[0].y)
            points.zipWithNext { from, to ->
                val x = (from.x + to.x) / 2
                cubicTo(x, from.y, x, to.y, to.x, to.y)
            }
        }
        val area = Path().apply {
            addPath(line)
            lineTo(size.width, middle)
            lineTo(0f, middle)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.25f), Color.Transparent)))
        drawPath(line, color, style = Stroke(2.5.dp.toPx()))
        points.forEach { drawCircle(Color.White, 3.dp.toPx(), it) }
    }
}

private fun percent(value: Float) = "${round(value).toInt()}%"

private fun decibels(value: Float) = if (value == 0f) "0.0" else String.format(Locale.getDefault(), "%+.1f", value)
