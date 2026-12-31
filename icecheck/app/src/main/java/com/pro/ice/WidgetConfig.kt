package com.pro.ice

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Per-widget configuration, launched by the launcher when a widget is
 * placed (and on long-press reconfigure where the launcher supports it).
 */
class WidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // If the user backs out, the widget placement is cancelled.
        setResult(Activity.RESULT_CANCELED)
        val appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val providerClass = try {
            AppWidgetManager.getInstance(this)
                .getAppWidgetInfo(appWidgetId)?.provider?.className
        } catch (_: Exception) {
            null
        }
        val kind = widgetKindForProvider(providerClass ?: "")
        setContent {
            val context = LocalContext.current
            val systemDark =
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
            val tokens = remember {
                resolveTokens(
                    IceThemeId.fromId(IcePrefs.themeId(context)),
                    systemDark,
                    IcePrefs.accentColor(context).takeIf { it != 0L }?.let { Color(it) },
                    IcePrefs.glassIntensity(context),
                    IcePrefs.cornerScale(context),
                    bwVariant = BlackWhiteVariant.fromId(IcePrefs.bwVariant(context))
                )
            }
            IceTheme(tokens) {
                WidgetConfigScreen(
                    kind = kind,
                    initial = if (kind == WidgetKind.LyricsOnly) {
                        IcePrefs.lyricsOnlyWidgetConfig(context, appWidgetId)
                    } else {
                        IcePrefs.widgetConfig(context, appWidgetId)
                    },
                    onCancel = { finish() },
                    onSave = { config ->
                        IcePrefs.setWidgetConfig(context, appWidgetId, config)
                        IceWidgetUpdater.invalidatePlacedCache()
                        IceWidgetUpdater.loadPlaylistDataAsync(context)
                        IceWidgetUpdater.update(context)
                        val result = Intent().putExtra(
                            AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId
                        )
                        setResult(Activity.RESULT_OK, result)
                        finish()
                    }
                )
            }
        }
    }
}

@Composable
private fun WidgetConfigScreen(
    kind: WidgetKind,
    initial: WidgetConfig,
    onCancel: () -> Unit,
    onSave: (WidgetConfig) -> Unit
) {
    val tokens = LocalIce.current
    var config by remember { mutableStateOf(initial) }
    Column(
        Modifier.fillMaxSize()
            .background(tokens.background)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Text("Customize widget", style = IceType.screenTitle, color = tokens.textPrimary)
        Spacer(Modifier.height(4.dp))
        Text(
            kind.label + " · follows your ICE theme" +
                if (tokens.monochrome) " · strictly grayscale" else "",
            style = IceType.metadata, color = tokens.textSecondary
        )
        Spacer(Modifier.height(16.dp))
        GlassSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                WidgetConfigEditor(
                    kind = kind,
                    config = config,
                    onChange = { config = it }
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IceButton("Cancel", onCancel, primary = false)
            Spacer(Modifier.width(12.dp))
            IceButton("Save widget", { onSave(config) })
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * Shared widget options editor: used by the placement configuration
 * activity and by the global Widgets settings section (defaults for new
 * widgets).
 */
@Composable
fun WidgetConfigEditor(
    kind: WidgetKind?,
    config: WidgetConfig,
    onChange: (WidgetConfig) -> Unit,
    showPlaylistPicker: Boolean = kind == WidgetKind.Playlist
) {
    val tokens = LocalIce.current
    val context = LocalContext.current

    if (kind == WidgetKind.LyricsOnly) {
        LyricsOnlyWidgetEditor(config = config, onChange = onChange)
        return
    }

    if (showPlaylistPicker) {
        var playlists by remember { mutableStateOf<List<PlaylistEntity>>(emptyList()) }
        var counts by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
        var favoriteCount by remember { mutableStateOf(0) }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                try {
                    val dao = IceDatabase.get(context).dao()
                    playlists = dao.playlists()
                    counts = dao.playlistSongs().groupingBy { it.playlistId }.eachCount()
                    favoriteCount = dao.favoriteIds().size
                } catch (_: Exception) {}
            }
        }
        WidgetOptionLabel("Playlist")
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IceChip(
                "Favorites · $favoriteCount",
                selected = config.playlistId == -1L,
                onClick = { onChange(config.copy(playlistId = -1L)) }
            )
        }
        playlists.forEach { playlist ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IceChip(
                    "${playlist.name} · ${counts[playlist.id] ?: 0}",
                    selected = config.playlistId == playlist.id,
                    onClick = { onChange(config.copy(playlistId = playlist.id)) }
                )
            }
        }
        if (playlists.isEmpty()) {
            Text(
                "No custom playlists yet. Create one in ICE, then reconfigure this widget.",
                style = IceType.metadata, color = tokens.textSecondary,
                modifier = Modifier.padding(vertical = 6.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
    }

    WidgetOptionLabel("Style preset")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IceChip(
            "ICE theme",
            selected = config.stylePreset != "spotify",
            onClick = { onChange(config.copy(stylePreset = "default")) }
        )
        IceChip(
            "Spotify",
            selected = config.stylePreset == "spotify",
            onClick = { onChange(config.copy(stylePreset = "spotify")) }
        )
    }
    Text(
        "Spotify preset: charcoal surface, green accent and solid colors. " +
            "Your existing widget presets are unchanged.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))

    if (kind != WidgetKind.Lyrics) {
        WidgetOptionLabel("Background")
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WidgetBackground.entries.forEach { background ->
                IceChip(
                    background.label,
                    selected = config.background == background,
                    onClick = { onChange(config.copy(background = background)) }
                )
            }
        }
    }

    WidgetSliderRow(
        title = "Transparency",
        valueLabel = "${(config.transparency * 100).toInt()}%",
        fraction = config.transparency,
        onFraction = { onChange(config.copy(transparency = it)) }
    )
    WidgetSliderRow(
        title = "Corner radius",
        valueLabel = "${config.cornerRadiusDp} dp",
        fraction = config.cornerRadiusDp / 48f,
        onFraction = { onChange(config.copy(cornerRadiusDp = (it * 48).toInt())) }
    )
    WidgetSliderRow(
        title = "Text size",
        valueLabel = "${(config.textScale * 100).toInt()}%",
        fraction = (config.textScale - 0.7f) / 0.9f,
        onFraction = { onChange(config.copy(textScale = 0.7f + it * 0.9f)) }
    )

    WidgetToggleRow(
        "Album artwork", "Show the cover image", config.showArtwork
    ) { onChange(config.copy(showArtwork = it)) }
    WidgetToggleRow(
        "Playback controls", "Show transport buttons", config.showControls
    ) { onChange(config.copy(showControls = it)) }
    if (kind == null || kind == WidgetKind.Medium || kind == WidgetKind.Large ||
        kind == WidgetKind.Artwork || kind == WidgetKind.Lyrics
    ) {
        WidgetToggleRow(
            "Progress bar", "Show playback progress", config.showProgress
        ) { onChange(config.copy(showProgress = it)) }
    }

    if (kind == null || kind == WidgetKind.Lyrics) {
        Spacer(Modifier.height(8.dp))
        WidgetOptionLabel("Liquid Crystal lyrics")
        Text(
            "Deep-blue optical crystal for the lyrics widget. Blue Crystal " +
                "is the signature look; artwork stays secondary behind the glass." +
                if (tokens.monochrome) " BLACK & WHITE renders it in strict grayscale." else "",
            style = IceType.metadata, color = tokens.textSecondary,
            modifier = Modifier.padding(vertical = 6.dp)
        )
        // Live preview rendered by the same material renderer as the widget.
        val previewBitmap = remember(config, tokens.monochrome) {
            CrystalGlassRenderer.render(
                widthPx = 660, heightPx = 380,
                config = config,
                palette = deriveCrystalPalette(config, 0, tokens.monochrome),
                phase = 0,
                artwork = null,
                artworkKey = -1L,
                artworkColor = 0,
                monochrome = tokens.monochrome,
                cornerRadiusPx = config.cornerRadiusDp * 2f
            )
        }
        Box(
            Modifier.fillMaxWidth().height(190.dp)
                .clip(RoundedCornerShape(config.cornerRadiusDp.dp))
        ) {
            Image(
                bitmap = previewBitmap.asImageBitmap(),
                contentDescription = "Liquid Crystal preview",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
            Column(
                Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "previous line",
                    style = IceType.metadata, color = Color(0xFF9FC6E8)
                )
                Text(
                    "Current lyric line",
                    style = IceType.screenTitle, color = Color.White,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
                Text(
                    "next line",
                    style = IceType.metadata, color = Color(0xFF9FC6E8)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CrystalPreset.entries.take(2).forEach { preset ->
                IceChip(
                    preset.label,
                    selected = config.crystalPreset == preset.id,
                    onClick = { onChange(config.copy(crystalPreset = preset.id)) }
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CrystalPreset.entries.drop(2).forEach { preset ->
                IceChip(
                    preset.label,
                    selected = config.crystalPreset == preset.id,
                    onClick = { onChange(config.copy(crystalPreset = preset.id)) }
                )
            }
        }
        if (!tokens.monochrome) {
            Spacer(Modifier.height(8.dp))
            WidgetOptionLabel("Crystal tint")
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CrystalHueWheel(
                    tintArgb = config.crystalTintArgb,
                    onTint = { onChange(config.copy(crystalTintArgb = it)) }
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (config.crystalTintArgb == 0) "Preset tint"
                        else "Custom tint",
                        style = IceType.bodyMedium, color = tokens.textPrimary
                    )
                    Text(
                        "Drag around the wheel to recolor the glass. " +
                            "Reflections and edges keep their crystal depth.",
                        style = IceType.metadata, color = tokens.textSecondary
                    )
                    Spacer(Modifier.height(8.dp))
                    IceChip(
                        "Use preset tint",
                        selected = config.crystalTintArgb == 0,
                        onClick = { onChange(config.copy(crystalTintArgb = 0)) }
                    )
                }
            }
        }
        WidgetSliderRow(
            title = "Highlight intensity",
            valueLabel = "${(config.crystalHighlight * 100).toInt()}%",
            fraction = config.crystalHighlight,
            onFraction = { onChange(config.copy(crystalHighlight = it)) }
        )
        WidgetSliderRow(
            title = "Reflection brightness",
            valueLabel = "${(config.crystalReflection * 100).toInt()}%",
            fraction = config.crystalReflection,
            onFraction = { onChange(config.copy(crystalReflection = it)) }
        )
        WidgetSliderRow(
            title = "Edge glow",
            valueLabel = "${(config.crystalEdgeGlow * 100).toInt()}%",
            fraction = config.crystalEdgeGlow,
            onFraction = { onChange(config.copy(crystalEdgeGlow = it)) }
        )
        WidgetToggleRow(
            "Artwork background", "Album art as a soft layer beneath the crystal",
            config.lyricsArtworkBackground
        ) { onChange(config.copy(lyricsArtworkBackground = it)) }
        WidgetToggleRow(
            "Artwork accent", "Tint accents from the album artwork colors",
            config.crystalArtworkAccent
        ) { onChange(config.copy(crystalArtworkAccent = it)) }
        WidgetToggleRow(
            "Reduce animations", "Freeze liquid reflections between lyric lines",
            config.crystalReduceAnimations
        ) { onChange(config.copy(crystalReduceAnimations = it)) }
        WidgetToggleRow(
            "Previous & next lines", "Show surrounding lyric lines",
            config.lyricsShowSurrounding
        ) { onChange(config.copy(lyricsShowSurrounding = it)) }
        WidgetSliderRow(
            title = "Lyric font size",
            valueLabel = "${config.lyricsFontSp} sp",
            fraction = (config.lyricsFontSp - 12) / 20f,
            onFraction = {
                onChange(config.copy(lyricsFontSp = 12 + (it * 20).toInt()))
            }
        )
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IceChip(
                "Centered",
                selected = config.lyricsAlignment == "center",
                onClick = { onChange(config.copy(lyricsAlignment = "center")) }
            )
            IceChip(
                "Left aligned",
                selected = config.lyricsAlignment == "start",
                onClick = { onChange(config.copy(lyricsAlignment = "start")) }
            )
        }
        CrystalSavedPresetsEditor(config = config, onChange = onChange)
    }

    Spacer(Modifier.height(8.dp))
    WidgetOptionLabel("Accent")
    if (tokens.monochrome) {
        Text(
            "BLACK & WHITE is strictly grayscale, so the accent follows the theme.",
            style = IceType.metadata, color = tokens.textSecondary,
            modifier = Modifier.padding(vertical = 6.dp)
        )
    } else {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .background(tokens.accent)
                    .border(
                        if (config.accentArgb == 0) 2.dp else 1.dp,
                        if (config.accentArgb == 0) tokens.textPrimary else tokens.hairline,
                        CircleShape
                    )
                    .clickable(role = Role.Button) {
                        onChange(config.copy(accentArgb = 0))
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("A", style = IceType.caption, color = tokens.onAccent)
            }
            AccentSwatches.take(6).forEach { (_, color) ->
                val argb = color.toArgb()
                Box(
                    Modifier.size(34.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(
                            if (config.accentArgb == argb) 2.dp else 1.dp,
                            if (config.accentArgb == argb) tokens.textPrimary
                            else tokens.hairline,
                            CircleShape
                        )
                        .clickable(role = Role.Button) {
                            onChange(config.copy(accentArgb = argb))
                        }
                )
            }
        }
        Text(
            "First swatch follows the theme accent.",
            style = IceType.metadata, color = tokens.textSecondary
        )
    }
}

@Composable
private fun WidgetOptionLabel(text: String) {
    val tokens = LocalIce.current
    Text(text, style = IceType.bodyMedium, color = tokens.textPrimary)
}

@Composable
private fun WidgetSliderRow(
    title: String,
    valueLabel: String,
    fraction: Float,
    onFraction: (Float) -> Unit
) {
    val tokens = LocalIce.current
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                title, style = IceType.bodyMedium, color = tokens.textPrimary,
                modifier = Modifier.weight(1f)
            )
            Text(valueLabel, style = IceType.metadata, color = tokens.textSecondary)
        }
        IceSlider(fraction = fraction.coerceIn(0f, 1f), onSeek = onFraction, plain = true)
    }
}

@Composable
private fun WidgetToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(subtitle, style = IceType.metadata, color = tokens.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = tokens.onAccent,
                checkedTrackColor = tokens.accent,
                uncheckedThumbColor = tokens.textSecondary,
                uncheckedTrackColor = tokens.surfaceVariant
            )
        )
    }
}

/**
 * Circular rainbow hue picker for the crystal tint. Top of the wheel is
 * hue 0 and hue increases clockwise, matching [hueFromWheelOffset].
 */
@Composable
fun CrystalHueWheel(tintArgb: Int, onTint: (Int) -> Unit) {
    val tokens = LocalIce.current
    val wheelColors = remember {
        (0..12).map { Color(hsvToArgb(it * 30f, 0.85f, 0.95f)) }
    }
    Canvas(
        Modifier.size(132.dp)
            .pointerInput(Unit) {
                fun pick(offset: Offset) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val hue = hueFromWheelOffset(
                        offset.x - center.x, offset.y - center.y
                    )
                    onTint(wheelTintArgb(hue))
                }
                detectDragGestures(
                    onDragStart = { pick(it) },
                    onDrag = { change, _ -> pick(change.position) }
                )
            }
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val ringRadius = size.minDimension / 2f - 14f
        drawCircle(
            brush = Brush.sweepGradient(wheelColors, center),
            radius = ringRadius,
            center = center,
            style = Stroke(width = 26f)
        )
        // Center shows the current tint (or the signature blue).
        drawCircle(
            color = if (tintArgb != 0) Color(tintArgb) else Color(0xFF0B6FE0),
            radius = ringRadius - 30f,
            center = center
        )
        drawCircle(
            color = tokens.hairline,
            radius = ringRadius - 30f,
            center = center,
            style = Stroke(width = 2f)
        )
        if (tintArgb != 0) {
            // Marker at the selected hue.
            val hue = run {
                val r = argbRed(tintArgb) / 255f
                val g = argbGreen(tintArgb) / 255f
                val b = argbBlue(tintArgb) / 255f
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val delta = maxC - minC
                if (delta == 0f) 0f else {
                    val segment = when (maxC) {
                        r -> ((g - b) / delta) % 6f
                        g -> (b - r) / delta + 2f
                        else -> (r - g) / delta + 4f
                    }
                    ((segment * 60f) % 360f + 360f) % 360f
                }
            }
            val angle = Math.toRadians((hue - 90f).toDouble())
            val marker = Offset(
                center.x + (ringRadius * kotlin.math.cos(angle)).toFloat(),
                center.y + (ringRadius * kotlin.math.sin(angle)).toFloat()
            )
            drawCircle(Color.White, radius = 15f, center = marker)
            drawCircle(Color(tintArgb), radius = 11f, center = marker)
        }
    }
}

/** Save / apply / delete named crystal presets (stored in prefs). */
@Composable
private fun CrystalSavedPresetsEditor(
    config: WidgetConfig,
    onChange: (WidgetConfig) -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    var presets by remember { mutableStateOf(IcePrefs.crystalPresets(context)) }
    var name by remember { mutableStateOf("") }
    Spacer(Modifier.height(10.dp))
    WidgetOptionLabel("Saved crystal presets")
    if (presets.isEmpty()) {
        Text(
            "Save the current crystal look to reuse it on other widgets.",
            style = IceType.metadata, color = tokens.textSecondary,
            modifier = Modifier.padding(vertical = 6.dp)
        )
    }
    presets.forEach { preset ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                Modifier.size(26.dp).clip(CircleShape)
                    .background(
                        Color(
                            deriveCrystalPalette(
                                preset.applyTo(config), 0, tokens.monochrome
                            ).electric
                        )
                    )
                    .border(1.dp, tokens.hairline, CircleShape)
            )
            Text(
                preset.name, style = IceType.bodyMedium,
                color = tokens.textPrimary, modifier = Modifier.weight(1f)
            )
            IceChip("Apply", selected = false, onClick = { onChange(preset.applyTo(config)) })
            IceChip("Delete", selected = false, onClick = {
                presets = presets.filter { it != preset }
                IcePrefs.setCrystalPresets(context, presets)
            })
        }
    }
    Spacer(Modifier.height(6.dp))
    IceTextField(name, { name = it }, "Preset name")
    Spacer(Modifier.height(8.dp))
    IceButton(
        "Save current as preset",
        {
            val saved = CrystalSavedPreset.fromConfig(
                name.ifBlank { "My crystal" }, config
            )
            presets = (presets.filter { it.name != saved.name } + saved).take(24)
            IcePrefs.setCrystalPresets(context, presets)
            name = ""
        },
        primary = false
    )
}

// ---------------------------------------------------------------------------
// Lyrics-only widget (v2.10): dedicated editor with live preview, plus a
// self-contained Settings section the parent can wire into Settings.
// ---------------------------------------------------------------------------

/**
 * Settings section for the lyrics-only widget's global defaults.
 * Self-contained: reads/writes [IcePrefs.lyricsOnlyWidgetDefaultConfig]
 * and refreshes placed widgets. Widgets customized individually keep
 * their own options; uncustomized ones follow these defaults.
 */
@Composable
fun LyricsOnlyWidgetSettingsSection(modifier: Modifier = Modifier) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    var config by remember {
        mutableStateOf(IcePrefs.lyricsOnlyWidgetDefaultConfig(context))
    }
    Column(modifier.fillMaxWidth()) {
        Text(
            "Lyrics only widget",
            style = IceType.sectionTitle, color = tokens.textPrimary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Just the lyric lines on your home screen — no title, artwork " +
                "or controls. These defaults apply to new lyrics-only " +
                "widgets and any you have not customized individually. " +
                "Tap the widget to open lyrics in ICE.",
            style = IceType.metadata, color = tokens.textSecondary
        )
        Spacer(Modifier.height(12.dp))
        LyricsOnlyWidgetEditor(
            config = config,
            onChange = { updated ->
                config = updated
                IcePrefs.setLyricsOnlyWidgetDefaultConfig(context, updated)
                IceWidgetUpdater.update(context)
            }
        )
    }
}

@Composable
private fun LyricsOnlyWidgetEditor(
    config: WidgetConfig,
    onChange: (WidgetConfig) -> Unit
) {
    val tokens = LocalIce.current
    val layout = LyricsOnlyLayout.fromId(config.lyricsOnlyLayout)

    LyricsOnlyPreview(config)
    Spacer(Modifier.height(14.dp))

    WidgetOptionLabel("Layout")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LyricsOnlyLayout.entries.take(2).forEach { entry ->
            IceChip(
                entry.label,
                selected = layout == entry,
                onClick = { onChange(config.copy(lyricsOnlyLayout = entry.id)) }
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LyricsOnlyLayout.entries.drop(2).forEach { entry ->
            IceChip(
                entry.label,
                selected = layout == entry,
                onClick = { onChange(config.copy(lyricsOnlyLayout = entry.id)) }
            )
        }
    }
    Text(
        when (layout) {
            LyricsOnlyLayout.Minimal -> "Current line only."
            LyricsOnlyLayout.Focus ->
                "Previous, current and next lines; side lines stay smaller."
            LyricsOnlyLayout.Centered ->
                "Centered lines at near-equal size."
            LyricsOnlyLayout.Large -> "Big type, readable from a distance."
        },
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))

    WidgetOptionLabel("Style preset")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IceChip(
            "ICE theme",
            selected = config.stylePreset != "spotify",
            onClick = { onChange(config.copy(stylePreset = "default")) }
        )
        IceChip(
            "Spotify",
            selected = config.stylePreset == "spotify",
            onClick = { onChange(config.copy(stylePreset = "spotify")) }
        )
    }
    Text(
        "Spotify preset: charcoal background with a green active line. " +
            "Colors below override either preset.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))

    if (tokens.monochrome) {
        Text(
            "BLACK & WHITE is strictly grayscale, so lyric and background " +
                "colors follow the theme.",
            style = IceType.metadata, color = tokens.textSecondary,
            modifier = Modifier.padding(vertical = 6.dp)
        )
    } else {
        LyricsOnlyColorRow("Text color", config.lyricsOnlyTextArgb) {
            onChange(config.copy(lyricsOnlyTextArgb = it))
        }
        LyricsOnlyColorRow("Active line color", config.lyricsOnlyActiveArgb) {
            onChange(config.copy(lyricsOnlyActiveArgb = it))
        }
        LyricsOnlyColorRow("Previous line color", config.lyricsOnlyPreviousArgb) {
            onChange(config.copy(lyricsOnlyPreviousArgb = it))
        }
        LyricsOnlyColorRow("Next line color", config.lyricsOnlyNextArgb) {
            onChange(config.copy(lyricsOnlyNextArgb = it))
        }
        Text(
            "\"Theme\" follows your ICE theme; the active line then uses " +
                "your lyric color (Spotify Green by default).",
            style = IceType.metadata, color = tokens.textSecondary
        )
        Spacer(Modifier.height(10.dp))
    }

    WidgetSliderRow(
        title = "Font size",
        valueLabel = "${(config.lyricsOnlyFontScale * 100).toInt()}%",
        fraction = (config.lyricsOnlyFontScale - 0.7f) / 1.1f,
        onFraction = {
            onChange(config.copy(lyricsOnlyFontScale = 0.7f + it * 1.1f))
        }
    )
    WidgetToggleRow(
        "Bold active line", "Emphasize the current lyric", config.lyricsOnlyBold
    ) { onChange(config.copy(lyricsOnlyBold = it)) }

    WidgetOptionLabel("Alignment")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        listOf("start" to "Left", "center" to "Center", "end" to "Right")
            .forEach { (id, label) ->
                IceChip(
                    label,
                    selected = lyricsOnlyAlignment(config) == id,
                    onClick = { onChange(config.copy(lyricsOnlyAlignment = id)) }
                )
            }
    }
    if (layout == LyricsOnlyLayout.Centered) {
        Text(
            "The Centered layout always centers its lines.",
            style = IceType.metadata, color = tokens.textSecondary
        )
    }
    WidgetSliderRow(
        title = "Line spacing",
        valueLabel = "${(config.lyricsOnlyLineSpacing * 100).toInt()}%",
        fraction = (config.lyricsOnlyLineSpacing - 0.9f) / 0.9f,
        onFraction = {
            onChange(config.copy(lyricsOnlyLineSpacing = 0.9f + it * 0.9f))
        }
    )
    if (layout != LyricsOnlyLayout.Minimal) {
        WidgetSliderRow(
            title = "Visible lines",
            valueLabel = "${config.lyricsOnlyLineCount}",
            fraction = (config.lyricsOnlyLineCount - 1) / 4f,
            onFraction = {
                onChange(
                    config.copy(
                        lyricsOnlyLineCount = (1 + (it * 4f + 0.5f).toInt())
                            .coerceIn(1, 5)
                    )
                )
            }
        )
    }

    Spacer(Modifier.height(8.dp))
    WidgetOptionLabel("Background")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LyricsOnlyBackground.entries.forEach { background ->
            IceChip(
                background.label,
                selected = LyricsOnlyBackground.fromId(
                    config.lyricsOnlyBackground
                ) == background,
                onClick = {
                    onChange(config.copy(lyricsOnlyBackground = background.id))
                }
            )
        }
    }
    if (!tokens.monochrome &&
        LyricsOnlyBackground.fromId(config.lyricsOnlyBackground) !=
        LyricsOnlyBackground.Transparent
    ) {
        LyricsOnlyColorRow("Background color", config.lyricsOnlyBackgroundArgb) {
            onChange(config.copy(lyricsOnlyBackgroundArgb = it))
        }
    }
    if (LyricsOnlyBackground.fromId(config.lyricsOnlyBackground) !=
        LyricsOnlyBackground.Transparent
    ) {
        WidgetSliderRow(
            title = "Transparency",
            valueLabel = "${(config.lyricsOnlyTransparency * 100).toInt()}%",
            fraction = config.lyricsOnlyTransparency,
            onFraction = { onChange(config.copy(lyricsOnlyTransparency = it)) }
        )
    }
    WidgetSliderRow(
        title = "Corner radius",
        valueLabel = "${config.lyricsOnlyCornerRadiusDp} dp",
        fraction = config.lyricsOnlyCornerRadiusDp / 48f,
        onFraction = {
            onChange(config.copy(lyricsOnlyCornerRadiusDp = (it * 48).toInt()))
        }
    )
    WidgetSliderRow(
        title = "Padding",
        valueLabel = "${config.lyricsOnlyPaddingDp} dp",
        fraction = config.lyricsOnlyPaddingDp / 40f,
        onFraction = {
            onChange(config.copy(lyricsOnlyPaddingDp = (it * 40).toInt()))
        }
    )
}

/** Live Compose mock of the lyrics-only widget using the same pure
 *  sizing/color derivation as the RemoteViews renderer. */
@Composable
private fun LyricsOnlyPreview(config: WidgetConfig) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val theme = WidgetThemeColors(
        background = tokens.background.toArgb(),
        surface = tokens.surface.toArgb(),
        surfaceVariant = tokens.surfaceVariant.toArgb(),
        textPrimary = tokens.textPrimary.toArgb(),
        textSecondary = tokens.textSecondary.toArgb(),
        accent = tokens.accent.toArgb(),
        onAccent = tokens.onAccent.toArgb(),
        glassTint = tokens.glassTint.toArgb(),
        isDark = tokens.isDark,
        monochrome = tokens.monochrome
    )
    val lyricActive = resolveActiveLyricArgb(
        IcePrefs.lyricStyle(context),
        theme.accent, tokens.monochrome, theme.textPrimary
    )
    val colors = deriveLyricsOnlyColors(theme, config, lyricActive)
    val layout = LyricsOnlyLayout.fromId(config.lyricsOnlyLayout)
    val slotCount = lyricsOnlySlotCount(config)
    val before = (slotCount - 1) / 2
    val after = slotCount - 1 - before
    val samples = mapOf(
        -2 to "the line before that",
        -1 to "previous line",
        0 to "Current lyric line",
        1 to "next line",
        2 to "the line after that"
    )
    val align = lyricsOnlyAlignment(config)
    val textAlign = when (align) {
        "start" -> TextAlign.Start
        "end" -> TextAlign.End
        else -> TextAlign.Center
    }
    val horizontal = when (align) {
        "start" -> Alignment.Start
        "end" -> Alignment.End
        else -> Alignment.CenterHorizontally
    }
    Box(
        Modifier.fillMaxWidth()
            .height(if (layout == LyricsOnlyLayout.Large) 220.dp else 170.dp)
            .clip(RoundedCornerShape(config.lyricsOnlyCornerRadiusDp.dp))
            .background(tokens.surfaceVariant)
            .background(
                Brush.verticalGradient(
                    listOf(Color(colors.backgroundTop), Color(colors.backgroundBottom))
                )
            )
            .border(
                1.dp, Color(colors.borderTop),
                RoundedCornerShape(config.lyricsOnlyCornerRadiusDp.dp)
            )
    ) {
        Column(
            Modifier.fillMaxSize()
                .padding(config.lyricsOnlyPaddingDp.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = horizontal
        ) {
            for (offset in -before..after) {
                val isCurrent = offset == 0
                val fontSp = if (isCurrent) {
                    lyricsOnlyCurrentFontSp(config)
                } else {
                    lyricsOnlySideFontSp(config)
                }
                Text(
                    samples[offset] ?: "",
                    color = Color(
                        when {
                            isCurrent -> colors.active
                            offset < 0 -> colors.previous
                            else -> colors.next
                        }
                    ),
                    fontSize = fontSp.sp,
                    lineHeight = (fontSp * config.lyricsOnlyLineSpacing).sp,
                    fontWeight = if (isCurrent && config.lyricsOnlyBold) {
                        FontWeight.Bold
                    } else {
                        FontWeight.Normal
                    },
                    textAlign = textAlign,
                    maxLines = if (isCurrent) 3 else 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
    if (LyricsOnlyBackground.fromId(config.lyricsOnlyBackground) ==
        LyricsOnlyBackground.Transparent
    ) {
        Text(
            "Transparent background: your wallpaper shows through on the " +
                "home screen.",
            style = IceType.metadata, color = tokens.textSecondary,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

@Composable
private fun LyricsOnlyColorRow(
    label: String,
    valueArgb: Int,
    onChange: (Int) -> Unit
) {
    val tokens = LocalIce.current
    WidgetOptionLabel(label)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IceChip(
            "Theme",
            selected = valueArgb == 0,
            onClick = { onChange(0) }
        )
        val swatches = listOf(
            Color.White, Color(0xFFB3B3B3), Color.Black,
            Color(SPOTIFY_GREEN_ARGB)
        ) + AccentSwatches.take(3).map { it.second }
        swatches.forEach { color ->
            val argb = color.toArgb()
            Box(
                Modifier.size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onChange(argb) },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(30.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(
                            if (valueArgb == argb) 2.dp else 1.dp,
                            if (valueArgb == argb) tokens.textPrimary
                            else tokens.hairline,
                            CircleShape
                        )
                )
            }
        }
    }
}
