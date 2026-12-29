package com.pro.ice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Settings → Appearance → Controls → Slider Studio (v2.7).
 * Live interactive preview, geometry × preset selection, dimensions,
 * thumb, dynamic album colors, animation and per-scope apply.
 * The Studio's own dimension controls use plain sliders to stay usable
 * whatever geometry is selected.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SliderStudioSection() {
    val tokens = LocalIce.current
    val studio = LocalSliderStudio.current ?: return
    val state = studio.state
    var scope by remember { mutableStateOf(SliderScope.Playback) }
    val config = state.configFor(scope)
    var preview by remember { mutableFloatStateOf(0.42f) }

    fun update(updated: SliderConfig) =
        studio.onStateChange(state.withConfig(scope, updated))

    fun updateDynamic(updated: DynamicColorSettings) =
        studio.onStateChange(state.copy(dynamic = updated))

    Column(Modifier.fillMaxWidth()) {
        Text(
            "Customize slider track geometry, appearance and thumbs, plus " +
                "colors extracted from the current album artwork. Drag the preview. " +
                "Tip: while dragging any slider, pull your finger away from the " +
                "track for finer precision; double-tap resets where a default exists.",
            style = IceType.metadata, color = tokens.textSecondary
        )
        Spacer(Modifier.height(12.dp))

        // Scope selector
        Text("Editing", style = IceType.label, color = tokens.textSecondary)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SliderScope.entries.forEach { entry ->
                IceChip(entry.label, selected = scope == entry, onClick = { scope = entry })
            }
        }
        Spacer(Modifier.height(14.dp))

        // Live preview
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(tokens.radius(22.dp)),
            strong = true
        ) {
            Column(Modifier.fillMaxWidth().paddingStudio()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Live preview", style = IceType.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f))
                    Text("${(preview * 100).roundToInt()}%", style = IceType.caption, color = tokens.textSecondary)
                }
                Spacer(Modifier.height(6.dp))
                IceConfigSlider(
                    fraction = preview,
                    onSeek = { preview = it },
                    onDrag = { preview = it },
                    configOverride = config,
                    description = "Slider preview",
                    waveformSeed = 42,
                    defaultFraction = 0.42f
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        // Geometry
        StudioLabel("Track shape")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SliderGeometry.entries.forEach { geometry ->
                IceChip(geometry.label, selected = config.geometry == geometry, onClick = {
                    update(config.copy(geometry = geometry))
                })
            }
        }
        Spacer(Modifier.height(10.dp))
        when (config.geometry) {
            SliderGeometry.Arc -> PlainSlider(
                "Arc depth", "${(config.arcDepth * 100).roundToInt()}%",
                config.arcDepth
            ) { update(config.copy(arcDepth = it)) }
            SliderGeometry.Circular -> {
                PlainSlider("Start angle", "${config.startAngleDeg.roundToInt()}°",
                    (config.startAngleDeg % 360f) / 360f
                ) { update(config.copy(startAngleDeg = it * 360f)) }
                PlainSlider("Sweep angle", "${config.sweepAngleDeg.roundToInt()}°",
                    (config.sweepAngleDeg - 30f) / 320f
                ) { update(config.copy(sweepAngleDeg = 30f + it * 320f)) }
                StudioToggle("Center value", "Show the value inside the circle", config.centerValue) {
                    update(config.copy(centerValue = it))
                }
            }
            SliderGeometry.Spiral -> {
                PlainSlider("Turns", String.format("%.2f", config.spiralTurns),
                    (config.spiralTurns - 0.75f) / 3.25f
                ) { update(config.copy(spiralTurns = 0.75f + it * 3.25f)) }
                PlainSlider("Inner spacing", "${(config.spiralSpacing * 100).roundToInt()}%",
                    (config.spiralSpacing - 0.05f) / 0.55f
                ) { update(config.copy(spiralSpacing = 0.05f + it * 0.55f)) }
                StudioToggle("Center value", "Show the value inside the spiral", config.centerValue) {
                    update(config.copy(centerValue = it))
                }
            }
            SliderGeometry.Wave -> {
                PlainSlider("Amplitude", "${(config.waveAmplitude * 100).roundToInt()}%",
                    config.waveAmplitude
                ) { update(config.copy(waveAmplitude = it)) }
                PlainSlider("Frequency", String.format("%.1f", config.waveFrequency),
                    (config.waveFrequency - 0.5f) / 4.5f
                ) { update(config.copy(waveFrequency = 0.5f + it * 4.5f)) }
            }
            SliderGeometry.Straight -> {
                StudioToggle("Waveform background", "Deterministic waveform behind the playback track", config.waveformBackground) {
                    update(config.copy(waveformBackground = it))
                }
            }
            SliderGeometry.Vertical -> {
                Text(
                    "Vertical sliders suit volume and compact controls; the value increases upward.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        // Appearance preset
        StudioLabel("Appearance")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SliderPreset.entries.forEach { preset ->
                IceChip(preset.label, selected = config.preset == preset, onClick = {
                    update(config.copy(preset = preset))
                })
            }
        }
        Spacer(Modifier.height(12.dp))

        // Dimensions
        StudioLabel("Dimensions")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThicknessPreset.entries.forEach { preset ->
                IceChip(preset.label, selected = kotlin.math.abs(config.thicknessDp - preset.dp) < 0.26f, onClick = {
                    update(config.copy(thicknessDp = preset.dp))
                })
            }
        }
        Spacer(Modifier.height(8.dp))
        PlainSlider("Custom thickness", "${String.format("%.1f", config.thicknessDp)} dp",
            (config.thicknessDp - 1f) / 15f
        ) { update(config.copy(thicknessDp = 1f + it * 15f)) }
        PlainSlider("Active thickness", "${(config.activeThicknessScale * 100).roundToInt()}%",
            (config.activeThicknessScale - 0.4f) / 2.1f
        ) { update(config.copy(activeThicknessScale = 0.4f + it * 2.1f)) }
        PlainSlider("Inactive thickness", "${(config.inactiveThicknessScale * 100).roundToInt()}%",
            (config.inactiveThicknessScale - 0.4f) / 2.1f
        ) { update(config.copy(inactiveThicknessScale = 0.4f + it * 2.1f)) }
        PlainSlider("Track length", "${(config.lengthFraction * 100).roundToInt()}%",
            (config.lengthFraction - 0.4f) / 0.6f
        ) { update(config.copy(lengthFraction = 0.4f + it * 0.6f)) }
        PlainSlider("Corner radius", if (config.cornerRadiusDp >= 99f) "Pill" else "${config.cornerRadiusDp.roundToInt()} dp",
            (config.cornerRadiusDp.coerceAtMost(32f)) / 32f
        ) { update(config.copy(cornerRadiusDp = if (it > 0.97f) 999f else it * 32f)) }
        StudioToggle("Squared ends", "Flat end caps instead of rounded", config.squareEnds) {
            update(config.copy(squareEnds = it))
        }
        PlainSlider("Spacing", "${config.spacingDp.roundToInt()} dp", config.spacingDp / 24f) {
            update(config.copy(spacingDp = it * 24f))
        }

        // Thumb
        StudioLabel("Thumb")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SliderThumbShape.entries.forEach { shape ->
                IceChip(shape.label, selected = config.thumbShape == shape, onClick = {
                    update(config.copy(thumbShape = shape))
                })
            }
        }
        Spacer(Modifier.height(8.dp))
        PlainSlider("Thumb size", "${config.thumbSizeDp.roundToInt()} dp",
            (config.thumbSizeDp - 6f) / 34f
        ) { update(config.copy(thumbSizeDp = 6f + it * 34f)) }
        PlainSlider("Thumb transparency", "${((1f - config.thumbAlpha) * 100).roundToInt()}%",
            1f - config.thumbAlpha
        ) { update(config.copy(thumbAlpha = 1f - it)) }
        PlainSlider("Outer glow", "${(config.glow * 100).roundToInt()}%", config.glow) {
            update(config.copy(glow = it))
        }
        PlainSlider("Shadow", "${(config.shadow * 100).roundToInt()}%", config.shadow) {
            update(config.copy(shadow = it))
        }
        StudioToggle("Inner reflection", "Specular highlight on the thumb", config.thumbReflection) {
            update(config.copy(thumbReflection = it))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Thumb color", style = IceType.bodyMedium, color = tokens.textPrimary)
                Text(
                    if (config.thumbColorArgb == 0) "Following accent / album color"
                    else "Custom color — tap Default to follow accent again",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                IceChip("Default", selected = config.thumbColorArgb == 0, onClick = {
                    update(config.copy(thumbColorArgb = 0))
                })
            }
            Spacer(Modifier.width(12.dp))
            CrystalHueWheel(config.thumbColorArgb) { argb ->
                update(config.copy(thumbColorArgb = argb))
            }
        }
        Spacer(Modifier.height(14.dp))

        // Interaction / animation
        StudioLabel("Interaction & animation")
        StudioToggle("Floating value", "Value bubble follows your finger", config.floatingValue) {
            update(config.copy(floatingValue = it))
        }
        StudioToggle("Haptic feedback", "Tick on steps and zero crossings", config.haptics) {
            update(config.copy(haptics = it))
        }
        PlainSlider("Transition speed", "${(config.transitionSpeed * 100).roundToInt()}%",
            config.transitionSpeed
        ) { update(config.copy(transitionSpeed = it)) }

        // Dynamic album colors
        Spacer(Modifier.height(8.dp))
        StudioLabel("Dynamic album colors")
        val dynamic = state.dynamic
        StudioToggle(
            "Dynamic Album Colors",
            "Extract a palette from the current artwork (cached per album)",
            dynamic.enabled
        ) { updateDynamic(dynamic.copy(enabled = it)) }
        if (dynamic.enabled) {
            Text("Apply to", style = IceType.label, color = tokens.textSecondary)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DynamicScope.entries.forEach { entry ->
                    IceChip(entry.label, selected = dynamic.scope == entry, onClick = {
                        updateDynamic(dynamic.copy(scope = entry))
                    })
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Color harmony", style = IceType.label, color = tokens.textSecondary)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ColorHarmony.entries.forEach { entry ->
                    IceChip(entry.label, selected = dynamic.harmony == entry, onClick = {
                        updateDynamic(dynamic.copy(harmony = entry))
                    })
                }
            }
            Spacer(Modifier.height(8.dp))
            PlainSlider("Color intensity", "${(dynamic.intensity * 100).roundToInt()}%",
                dynamic.intensity
            ) { updateDynamic(dynamic.copy(intensity = it)) }
            StudioToggle(
                "Lock current palette",
                "Keep the current album colors across track changes",
                dynamic.locked
            ) { updateDynamic(dynamic.copy(locked = it)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Manual accent", style = IceType.bodyMedium, color = tokens.textPrimary)
                    Text(
                        if (dynamic.manualAccentArgb == 0) "Using album colors"
                        else "Manual color overrides album colors",
                        style = IceType.metadata, color = tokens.textSecondary
                    )
                    Spacer(Modifier.height(8.dp))
                    IceChip("Use album colors", selected = dynamic.manualAccentArgb == 0, onClick = {
                        updateDynamic(dynamic.copy(manualAccentArgb = 0))
                    })
                }
                Spacer(Modifier.width(12.dp))
                CrystalHueWheel(dynamic.manualAccentArgb) { argb ->
                    updateDynamic(dynamic.copy(manualAccentArgb = argb))
                }
            }
            Spacer(Modifier.height(8.dp))
            IceButton("Reset dynamic colors", onClick = {
                updateDynamic(DynamicColorSettings())
            }, primary = false)
        }

        // Apply scopes
        Spacer(Modifier.height(16.dp))
        StudioLabel("Apply")
        Text(
            "Changes above apply to ${scope.label.lowercase()} controls immediately and persist.",
            style = IceType.metadata, color = tokens.textSecondary
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            IceButton("Apply globally", onClick = {
                studio.onStateChange(state.applyGlobally(scope))
            })
            IceButton("Reset all sliders", onClick = {
                studio.onStateChange(state.resetAll())
            }, primary = false)
        }
    }
}

private fun Modifier.paddingStudio(): Modifier =
    this.padding(horizontal = 16.dp, vertical = 12.dp)

@Composable
private fun StudioLabel(text: String) {
    val tokens = LocalIce.current
    Text(text, style = IceType.label, color = tokens.textSecondary)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun PlainSlider(
    label: String,
    valueText: String,
    fraction: Float,
    onChange: (Float) -> Unit
) {
    LabeledSlider(
        label = label, valueText = valueText,
        fraction = fraction.coerceIn(0f, 1f), onChange = onChange,
        plain = true
    )
}

@Composable
private fun StudioToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
) {
    val tokens = LocalIce.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(subtitle, style = IceType.metadata, color = tokens.textSecondary)
        }
        Switch(
            checked = checked, onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = tokens.onAccent, checkedTrackColor = tokens.accent,
                uncheckedThumbColor = tokens.textSecondary, uncheckedTrackColor = tokens.surfaceVariant
            )
        )
    }
    Spacer(Modifier.height(6.dp))
}
