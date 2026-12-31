package com.pro.ice

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Appearance -> Color Studio (v2.9): solid/gradient color mode, circular
 * hue wheel with saturation/brightness, HEX/RGB input, live preview with
 * Apply/Cancel, recent/saved colors, named custom themes, and lyric color
 * settings. Nothing is applied permanently until the user confirms.
 */

@Composable
fun ColorStudioSection(
    appearance: AppearanceState,
    onAppearance: (AppearanceState) -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    var showPicker by remember { mutableStateOf(false) }
    var palettes by remember { mutableStateOf(IcePrefs.customPalettes(context)) }
    var paletteName by remember { mutableStateOf("") }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    Text("Color rendering", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(4.dp))
    Text(
        "Solid removes decorative gradients from buttons, sliders and active " +
            "states. Glass material and artwork keep their gradients.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ColorRenderMode.entries.forEach { mode ->
            IceChip(mode.label, selected = tokens.colorMode == mode, onClick = {
                onAppearance(appearance.copy(colorMode = mode))
            })
        }
    }
    Spacer(Modifier.height(16.dp))

    Text("Custom accent", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(4.dp))
    Text(
        "Pick any color on the wheel. Complementary colors are generated " +
            "with contrast checks.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(46.dp).clip(CircleShape)
                .background(tokens.accentBrush)
                .border(1.dp, tokens.hairline, CircleShape)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(argbToHex(tokens.accent.toArgb()), style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(
                if (appearance.accentOverride != null) "Custom accent applied"
                else "Using the theme accent",
                style = IceType.metadata, color = tokens.textSecondary
            )
        }
        IceButton("Open color wheel", onClick = { showPicker = true })
    }
    if (appearance.accentOverride != null) {
        Spacer(Modifier.height(8.dp))
        IceChip("Reset accent to theme default", selected = false, onClick = {
            onAppearance(appearance.copy(accentOverride = null))
        })
    }
    Spacer(Modifier.height(18.dp))

    Text("Custom themes", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(4.dp))
    Text(
        "Save the current accent as a named palette with generated " +
            "background, surface and text colors.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            IceTextField(paletteName, { paletteName = it }, "Theme name")
        }
        Spacer(Modifier.width(10.dp))
        IceButton("Save theme", onClick = {
            val name = paletteName.trim().ifBlank { "My theme ${palettes.size + 1}" }
            val palette = CustomPalette.generate(
                id = "palette_${System.currentTimeMillis()}",
                name = name,
                accentArgb = tokens.accent.toArgb(),
                dark = tokens.isDark
            )
            palettes = palettes + palette
            IcePrefs.setCustomPalettes(context, palettes)
            paletteName = ""
            status = "Saved \"$name\""
        })
    }
    if (palettes.isEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("No custom themes yet.", style = IceType.metadata, color = tokens.textSecondary)
    }
    palettes.forEach { palette ->
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(Color(palette.accentArgb))
                    .border(1.dp, tokens.hairline, CircleShape)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(palette.name, style = IceType.bodyMedium, color = tokens.textPrimary)
                Text(
                    "${argbToHex(palette.accentArgb)} · ${if (palette.dark) "Dark" else "Light"} base",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            val applied = appearance.themeId == IceThemeId.Custom &&
                appearance.appliedPaletteId == palette.id
            IceChip(if (applied) "Applied" else "Apply", selected = applied, onClick = {
                onAppearance(
                    appearance.copy(
                        themeId = IceThemeId.Custom,
                        appliedPaletteId = palette.id,
                        accentOverride = null
                    )
                )
                status = "Applied \"${palette.name}\""
            })
            Spacer(Modifier.width(6.dp))
            IceChip("Rename", selected = false, onClick = {
                renamingId = palette.id; renameText = palette.name
            })
            Spacer(Modifier.width(6.dp))
            IceChip("Delete", selected = false, onClick = {
                palettes = palettes.filter { it.id != palette.id }
                IcePrefs.setCustomPalettes(context, palettes)
                if (appearance.appliedPaletteId == palette.id) {
                    onAppearance(appearance.copy(appliedPaletteId = ""))
                }
                status = "Deleted \"${palette.name}\""
            })
        }
        if (renamingId == palette.id) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    IceTextField(renameText, { renameText = it }, "New name")
                }
                Spacer(Modifier.width(10.dp))
                IceButton("Save", onClick = {
                    val name = renameText.trim()
                    if (name.isNotEmpty()) {
                        palettes = palettes.map {
                            if (it.id == palette.id) it.copy(name = name) else it
                        }
                        IcePrefs.setCustomPalettes(context, palettes)
                    }
                    renamingId = null
                })
                Spacer(Modifier.width(8.dp))
                IceButton("Cancel", onClick = { renamingId = null }, primary = false)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    IceChip("Restore default themes", selected = false, onClick = {
        palettes = emptyList()
        IcePrefs.setCustomPalettes(context, palettes)
        IcePrefs.setRecentColors(context, emptyList())
        onAppearance(
            appearance.copy(
                themeId = IceThemeId.Midnight,
                accentOverride = null,
                appliedPaletteId = "",
                colorMode = null
            )
        )
        status = "Defaults restored"
    })
    if (status != null) {
        Spacer(Modifier.height(8.dp))
        Text(status!!, style = IceType.metadata, color = tokens.accent)
    }

    if (showPicker) {
        ColorPickerSheet(
            initialArgb = tokens.accent.toArgb(),
            onDismiss = { showPicker = false },
            onApply = { argb ->
                val recent = pushRecentColor(IcePrefs.recentColors(context), argb)
                IcePrefs.setRecentColors(context, recent)
                onAppearance(appearance.copy(accentOverride = Color(argb)))
                showPicker = false
            }
        )
    }
}

/** Circular hue wheel + saturation/brightness + HEX/RGB + live preview. */
@Composable
fun ColorPickerSheet(
    initialArgb: Int,
    onDismiss: () -> Unit,
    onApply: (Int) -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val initialHsv = remember(initialArgb) { argbToHsv(initialArgb) }
    var hue by remember { mutableFloatStateOf(initialHsv.first) }
    var saturation by remember { mutableFloatStateOf(initialHsv.second.coerceAtLeast(0.15f)) }
    var brightness by remember { mutableFloatStateOf(initialHsv.third.coerceAtLeast(0.2f)) }
    var hexText by remember { mutableStateOf(argbToHex(initialArgb)) }
    var hexError by remember { mutableStateOf<String?>(null) }
    var recent by remember { mutableStateOf(IcePrefs.recentColors(context)) }
    var saved by remember { mutableStateOf(IcePrefs.savedColors(context)) }

    val selectedArgb = hsvToArgb(hue, saturation, brightness)
    val selected = Color(selectedArgb)
    val secondary = Color(analogousArgb(selectedArgb))
    val complementary = Color(complementaryArgb(selectedArgb))

    fun setFromArgb(argb: Int) {
        val hsv = argbToHsv(argb)
        hue = hsv.first
        saturation = hsv.second
        brightness = hsv.third
        hexText = argbToHex(argb)
        hexError = null
    }

    IceSheet(title = "Color wheel", subtitle = "Preview, then Apply", onDismiss = onDismiss) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            HueWheel(
                hue = hue,
                selected = selected,
                onHue = {
                    hue = it
                    hexText = argbToHex(hsvToArgb(it, saturation, brightness))
                }
            )
        }
        Spacer(Modifier.height(14.dp))
        LabeledSlider(
            label = "Saturation",
            valueText = "${(saturation * 100).roundToInt()}%",
            fraction = saturation,
            onChange = {
                saturation = it
                hexText = argbToHex(hsvToArgb(hue, it, brightness))
            }
        )
        LabeledSlider(
            label = "Brightness",
            valueText = "${(brightness * 100).roundToInt()}%",
            fraction = brightness,
            onChange = {
                brightness = it
                hexText = argbToHex(hsvToArgb(hue, saturation, it))
            }
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                IceTextField(hexText, { hexText = it; hexError = null }, "HEX (#1ED760)")
            }
            Spacer(Modifier.width(10.dp))
            IceButton("Set", onClick = {
                val parsed = parseHexColor(hexText)
                if (parsed == null) {
                    hexError = "Enter a valid HEX color, e.g. #1ED760"
                } else {
                    setFromArgb(parsed)
                }
            })
        }
        if (hexError != null) {
            Spacer(Modifier.height(6.dp))
            Text(hexError!!, style = IceType.metadata, color = tokens.danger)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "R" to redOf(selectedArgb),
                "G" to greenOf(selectedArgb),
                "B" to blueOf(selectedArgb)
            ).forEach { (label, value) ->
                var text by remember(selectedArgb, label) { mutableStateOf(value.toString()) }
                Box(Modifier.weight(1f)) {
                    IceTextField(text, { input ->
                        text = input.filter { it.isDigit() }.take(3)
                        val v = text.toIntOrNull()?.coerceIn(0, 255)
                        if (v != null) {
                            val updated = when (label) {
                                "R" -> rgbArgb(v, greenOf(selectedArgb), blueOf(selectedArgb))
                                "G" -> rgbArgb(redOf(selectedArgb), v, blueOf(selectedArgb))
                                else -> rgbArgb(redOf(selectedArgb), greenOf(selectedArgb), v)
                            }
                            val hsv = argbToHsv(updated)
                            hue = hsv.first; saturation = hsv.second; brightness = hsv.third
                            hexText = argbToHex(updated)
                        }
                    }, label)
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        // Live preview: buttons, slider, progress, icons, nav, lyrics, dialog.
        Text("Live preview", style = IceType.bodyMedium, color = tokens.textPrimary)
        Spacer(Modifier.height(10.dp))
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(tokens.radius(20.dp)),
            strong = true
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape)
                            .background(
                                if (tokens.colorMode == ColorRenderMode.Solid) {
                                    Brush.verticalGradient(listOf(selected, selected))
                                } else {
                                    Brush.verticalGradient(listOf(selected, secondary))
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            IceIcons.Play, contentDescription = null,
                            tint = Color(onColorArgb(selectedArgb)),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Preview track", style = IceType.songTitle, color = tokens.textPrimary)
                        Text(
                            "Active lyric line",
                            style = IceType.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = selected
                        )
                    }
                    Icon(IceIcons.Heart, contentDescription = null, tint = selected)
                }
                Spacer(Modifier.height(14.dp))
                // Progress / slider track preview
                Box(
                    Modifier.fillMaxWidth().height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(tokens.surfaceVariant)
                ) {
                    Box(
                        Modifier.fillMaxWidth(0.62f).height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                if (tokens.colorMode == ColorRenderMode.Solid) {
                                    Brush.horizontalGradient(listOf(selected, selected))
                                } else {
                                    Brush.horizontalGradient(listOf(selected, secondary))
                                }
                            )
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(IceIcons.Home, IceIcons.Library, IceIcons.Search).forEachIndexed { i, icon ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                icon, contentDescription = null,
                                tint = if (i == 0) selected else tokens.textSecondary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.height(3.dp))
                            Box(
                                Modifier.size(5.dp).clip(CircleShape)
                                    .background(if (i == 0) selected else Color.Transparent)
                            )
                        }
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp))
                            .background(selected)
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    ) {
                        Text(
                            "Dialog action",
                            style = IceType.label,
                            color = Color(onColorArgb(selectedArgb))
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PreviewSwatch("Accent", selected)
                    PreviewSwatch("Secondary", secondary)
                    PreviewSwatch("Complementary", complementary)
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        if (recent.isNotEmpty()) {
            Text("Recent colors", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(recent) { argb ->
                    ColorDot(argb, selectedArgb == argb) { setFromArgb(argb) }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Saved colors", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.weight(1f))
            IceChip("Save current", selected = false, onClick = {
                saved = pushRecentColor(saved, selectedArgb, cap = 24)
                IcePrefs.setSavedColors(context, saved)
            })
        }
        if (saved.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(saved) { argb ->
                    ColorDot(argb, selectedArgb == argb) { setFromArgb(argb) }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton("Apply", onClick = { onApply(selectedArgb) }, icon = IceIcons.Check)
            IceButton("Cancel", onClick = onDismiss, primary = false)
            IceChip("Reset", selected = false, onClick = { setFromArgb(initialArgb) })
        }
    }
}

@Composable
private fun PreviewSwatch(label: String, color: Color) {
    val tokens = LocalIce.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(color)
                .border(1.dp, tokens.hairline, CircleShape)
        )
        Spacer(Modifier.height(4.dp))
        Text(label, style = IceType.caption, color = tokens.textSecondary)
        Text(argbToHex(color.toArgb()), style = IceType.caption, color = tokens.textTertiary)
    }
}

@Composable
private fun ColorDot(argb: Int, selected: Boolean, onClick: () -> Unit) {
    val tokens = LocalIce.current
    Box(
        Modifier.size(40.dp).clip(CircleShape)
            .background(Color(argb))
            .border(
                if (selected) 2.5.dp else 1.dp,
                if (selected) tokens.textPrimary else tokens.hairline,
                CircleShape
            )
            .clickable(role = Role.Button) { onClick() }
    )
}

/** Circular rainbow hue wheel; top is hue 0, clockwise increases. */
@Composable
fun HueWheel(hue: Float, selected: Color, onHue: (Float) -> Unit) {
    val tokens = LocalIce.current
    val wheelColors = remember {
        (0..12).map { Color(hsvToArgb(it * 30f, 0.9f, 0.95f)) }
    }
    Canvas(
        Modifier.size(196.dp)
            .pointerInput(Unit) {
                fun pick(offset: Offset) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    onHue(hueFromWheelOffset(offset.x - center.x, offset.y - center.y))
                }
                detectTapGestures { pick(it) }
            }
            .pointerInput(Unit) {
                fun pick(offset: Offset) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    onHue(hueFromWheelOffset(offset.x - center.x, offset.y - center.y))
                }
                detectDragGestures(
                    onDragStart = { pick(it) },
                    onDrag = { change, _ -> pick(change.position) }
                )
            }
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val ringRadius = size.minDimension / 2f - 18f
        drawCircle(
            brush = Brush.sweepGradient(wheelColors, center),
            radius = ringRadius,
            center = center,
            style = Stroke(width = 34f)
        )
        drawCircle(color = selected, radius = ringRadius - 42f, center = center)
        drawCircle(
            color = tokens.hairline, radius = ringRadius - 42f,
            center = center, style = Stroke(width = 2f)
        )
        val angle = Math.toRadians((hue - 90f).toDouble())
        val marker = Offset(
            center.x + (ringRadius * cos(angle)).toFloat(),
            center.y + (ringRadius * sin(angle)).toFloat()
        )
        drawCircle(Color.White, radius = 17f, center = marker)
        drawCircle(selected, radius = 12f, center = marker)
    }
}

// ---------------------------------------------------------------------------
// Lyric color settings (Settings -> Lyrics)
// ---------------------------------------------------------------------------

@Composable
fun LyricStyleSection() {
    val tokens = LocalIce.current
    val context = LocalContext.current
    var style by remember { mutableStateOf(IcePrefs.lyricStyle(context)) }
    var picking by remember { mutableStateOf<String?>(null) }

    fun update(updated: LyricStyleSettings) {
        style = updated
        IcePrefs.setLyricStyle(context, updated)
    }

    Text("Lyric highlighting", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(4.dp))
    Text(
        "The current line is highlighted as the song plays. Grayscale themes " +
            "always keep lyrics grayscale.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LyricColorMode.entries.forEach { mode ->
            IceChip(mode.label, selected = style.mode == mode, onClick = {
                update(style.copy(mode = mode))
            })
        }
    }
    Spacer(Modifier.height(12.dp))
    val activeArgb = resolveActiveLyricArgb(
        style, tokens.accent.toArgb(), tokens.monochrome, tokens.textPrimary.toArgb()
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(Color(activeArgb))
                .border(1.dp, tokens.hairline, CircleShape)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Active line color", style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(argbToHex(activeArgb), style = IceType.metadata, color = tokens.textSecondary)
        }
        if (style.mode == LyricColorMode.Custom) {
            IceButton("Pick", onClick = { picking = "active" })
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IceChip("Previous color", selected = false, onClick = { picking = "previous" })
        IceChip("Upcoming color", selected = false, onClick = { picking = "upcoming" })
        if (style.previousArgb != 0 || style.upcomingArgb != 0) {
            IceChip("Reset side colors", selected = false, onClick = {
                update(style.copy(previousArgb = 0, upcomingArgb = 0))
            })
        }
    }
    Spacer(Modifier.height(12.dp))
    LabeledSlider(
        label = "Highlight intensity",
        valueText = "${(style.highlightIntensity * 100).roundToInt()}%",
        fraction = style.highlightIntensity,
        onChange = { update(style.copy(highlightIntensity = it)) }
    )
    LabeledSlider(
        label = "Transition speed",
        valueText = "${(style.transitionSpeed * 100).roundToInt()}%",
        fraction = style.transitionSpeed,
        onChange = { update(style.copy(transitionSpeed = it)) }
    )
    Spacer(Modifier.height(6.dp))
    Text("Active line weight", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(9.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            "medium" to "Medium", "semibold" to "Semibold",
            "bold" to "Bold", "extrabold" to "Extra bold"
        ).forEach { (id, label) ->
            IceChip(label, selected = style.activeWeight == id, onClick = {
                update(style.copy(activeWeight = id))
            })
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IceChip(
            "Scale emphasis", selected = style.scaleEmphasis,
            onClick = { update(style.copy(scaleEmphasis = !style.scaleEmphasis)) }
        )
        IceChip(
            "Karaoke words", selected = style.karaoke,
            onClick = { update(style.copy(karaoke = !style.karaoke)) }
        )
    }
    Spacer(Modifier.height(6.dp))
    Text(
        "Karaoke word highlighting applies only when lyrics carry word-level " +
            "timestamps (enhanced LRC); ordinary synced lyrics highlight per line.",
        style = IceType.metadata, color = tokens.textSecondary
    )

    when (picking) {
        "active" -> ColorPickerSheet(
            initialArgb = style.customActiveArgb,
            onDismiss = { picking = null },
            onApply = { argb ->
                update(style.copy(customActiveArgb = argb, mode = LyricColorMode.Custom))
                picking = null
            }
        )
        "previous" -> ColorPickerSheet(
            initialArgb = if (style.previousArgb != 0) style.previousArgb
            else tokens.textTertiary.toArgb(),
            onDismiss = { picking = null },
            onApply = { argb -> update(style.copy(previousArgb = argb)); picking = null }
        )
        "upcoming" -> ColorPickerSheet(
            initialArgb = if (style.upcomingArgb != 0) style.upcomingArgb
            else tokens.textPrimary.toArgb(),
            onDismiss = { picking = null },
            onApply = { argb -> update(style.copy(upcomingArgb = argb)); picking = null }
        )
    }
}
