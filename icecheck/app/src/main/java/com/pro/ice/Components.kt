package com.pro.ice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as UiSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// Liquid Glass surface
// ---------------------------------------------------------------------------

/**
 * The ICE glass material: translucent fill with a vertical light falloff
 * and a reflective gradient border (bright top edge, darker bottom edge).
 * No drop shadow: behind translucent glass it shows through as an offset
 * dark shape (removed app-wide in v2.8.3). Real backdrop blur is reserved
 * for artwork layers; this
 * material stays cheap enough for navigation, sheets and cards.
 * (Original pre-v2.2 implementation, restored verbatim in v2.3.)
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(LocalIce.current.radius(24.dp)),
    strong: Boolean = false,
    content: @Composable () -> Unit
) {
    val tokens = LocalIce.current
    val fill = if (strong) tokens.glassFillStrong else tokens.glassFill
    val highlight = if (tokens.isDark) {
        Color.White.copy(alpha = 0.05f + 0.07f * tokens.glassIntensity)
    } else {
        Color.White.copy(alpha = 0.35f + 0.30f * tokens.glassIntensity)
    }
    Box(
        modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    0f to highlight,
                    0.35f to fill,
                    1f to fill
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(tokens.glassBorderTop, tokens.hairline, tokens.glassBorderBottom)
                ),
                shape = shape
            )
    ) { content() }
}

@Composable
fun Modifier.pressScale(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 500f),
        label = "pressScale"
    )
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
}

// ---------------------------------------------------------------------------
// Buttons & chips
// ---------------------------------------------------------------------------

@Composable
fun GlassIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 22.dp,
    active: Boolean = false,
    primary: Boolean = false,
    tint: Color? = null,
    glass: Boolean = true
) {
    val tokens = LocalIce.current
    val interaction = remember { MutableInteractionSource() }
    val contentColor = tint ?: when {
        primary -> tokens.onAccent
        active -> tokens.accent
        else -> tokens.textPrimary
    }
    val shape = CircleShape
    Box(
        modifier
            .size(size)
            .pressScale(interaction)
            .then(
                when {
                    primary -> Modifier
                        .clip(shape)
                        .background(tokens.accentBrush)
                        .border(1.dp, tokens.selectedBorderBrush, shape)
                    // No drop shadow here: the glass fill is translucent, so
                    // an elevation shadow shows through it as an offset dark
                    // disc behind/inside the round button.
                    glass -> Modifier
                        .clip(shape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    if (tokens.isDark) Color.White.copy(alpha = 0.10f)
                                    else Color.White.copy(alpha = 0.65f),
                                    tokens.glassFill
                                )
                            )
                        )
                        .border(
                            1.dp,
                            Brush.verticalGradient(
                                listOf(tokens.glassBorderTop, tokens.glassBorderBottom)
                            ),
                            shape
                        )
                    else -> Modifier.clip(shape)
                }
            )
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) { onClick() }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(iconSize))
        if (active && !primary) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 5.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(tokens.accent)
            )
        }
    }
}

@Composable
fun IceButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = true,
    danger: Boolean = false,
    enabled: Boolean = true
) {
    val tokens = LocalIce.current
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(tokens.radius(999.dp))
    val bg = when {
        !enabled -> tokens.surfaceVariant
        danger -> tokens.danger
        primary -> tokens.accent
        else -> tokens.glassFill
    }
    val fg = when {
        !enabled -> tokens.textTertiary
        danger -> if (tokens.monochrome) tokens.onAccent else if (tokens.isDark) Color(0xFF2A0A10) else Color.White
        primary -> tokens.onAccent
        else -> tokens.textPrimary
    }
    Row(
        modifier
            .height(48.dp)
            .pressScale(interaction)
            .clip(shape)
            .background(
                if (primary && enabled && !danger) tokens.accentBrush
                else Brush.verticalGradient(listOf(bg, bg))
            )
            .then(
                if (!primary) Modifier.border(
                    1.dp,
                    Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.glassBorderBottom)),
                    shape
                ) else Modifier
            )
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) { onClick() }
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = IceType.button, color = fg, maxLines = 1)
    }
}

@Composable
fun IceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null
) {
    val tokens = LocalIce.current
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(tokens.radius(999.dp))
    Row(
        Modifier
            .height(38.dp)
            .pressScale(interaction)
            .clip(shape)
            .background(if (selected) tokens.accentBrush else Brush.verticalGradient(listOf(tokens.glassFill, tokens.glassFill)))
            .border(
                1.dp,
                if (selected) tokens.selectedBorderBrush
                else Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.glassBorderBottom)),
                shape
            )
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) { onClick() }
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                icon, contentDescription = null,
                tint = if (selected) tokens.onAccent else tokens.textSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label,
            style = IceType.label,
            color = if (selected) tokens.onAccent else tokens.textSecondary,
            maxLines = 1
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val tokens = LocalIce.current
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = IceType.sectionTitle, color = tokens.textPrimary, modifier = Modifier.weight(1f))
        if (actionLabel != null && onAction != null) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(role = Role.Button) { onAction() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(actionLabel, style = IceType.label, color = tokens.accent)
                Icon(IceIcons.ChevronRight, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Artwork
// ---------------------------------------------------------------------------

/** Thin compatibility facade over [ArtworkEngine]. */
object ArtworkCache {
    fun get(song: Song): Bitmap? = ArtworkEngine.peek(song, 512)

    fun dominantColor(bitmap: Bitmap): Color? =
        ArtworkEngine.palette(bitmap)?.first?.let { Color(it.toArgb()) }
}

@Composable
fun rememberArtwork(song: Song?, targetPx: Int = 512): Bitmap? =
    rememberResolvedArtwork(song, targetPx).bitmap

/**
 * Centralized artwork resolution for every surface: manual > retrieved >
 * global default > transparent (empty). Reloads when [ArtworkEngine.version] bumps
 * (discovery, manual change, or global default change/removal).
 */
@Composable
fun rememberResolvedArtwork(song: Song?, targetPx: Int = 512): ResolvedArtwork {
    val context = LocalContext.current
    val version by ArtworkEngine.version.collectAsState()
    val resolved by produceState(
        initialValue = ResolvedArtwork(
            song?.let { ArtworkEngine.peek(it, targetPx) },
            ArtworkSourceKind.Transparent
        ),
        song?.id, targetPx, version
    ) {
        value = if (song == null) {
            ResolvedArtwork(null, ArtworkSourceKind.Transparent)
        } else {
            ArtworkEngine.loadResolved(context, song, targetPx)
        }
    }
    return resolved
}

/** Dominant + complementary artwork colors for dynamic backgrounds. */
@Composable
fun rememberArtworkPalette(song: Song?, enabled: Boolean): Pair<Color, Color>? {
    val bitmap = rememberArtwork(song, 256)
    val palette by produceState<Pair<Color, Color>?>(initialValue = null, bitmap, enabled) {
        value = if (!enabled || bitmap == null) null else withContext(Dispatchers.Default) {
            ArtworkEngine.palette(bitmap)?.let { (dominant, complementary) ->
                Color(dominant.toArgb()) to Color(complementary.toArgb())
            }
        }
    }
    return palette
}

@Composable
fun rememberDominantColor(song: Song?, enabled: Boolean): Color? =
    rememberArtworkPalette(song, enabled)?.first

@Composable
fun Artwork(
    song: Song?,
    size: Dp,
    modifier: Modifier = Modifier,
    corner: Dp = 14.dp,
    showBorder: Boolean = true
) {
    val tokens = LocalIce.current
    val targetPx = when {
        size == 0.dp -> 1024
        size >= 180.dp -> 1024
        size >= 90.dp -> 512
        else -> 256
    }
    val resolved = rememberResolvedArtwork(song, targetPx)
    val bitmap = resolved.bitmap
    // Global default artwork honors its display mode + corner setting;
    // real artwork keeps the existing design rounding and center crop.
    val context = LocalContext.current
    val artworkVersion by ArtworkEngine.version.collectAsState()
    val globalConfig = remember(artworkVersion) { GlobalArtworkStore.config(context) }
    val isGlobal = resolved.source == ArtworkSourceKind.Global
    val effectiveCorner = if (isGlobal && globalConfig.cornerRadiusDp >= 0f) {
        globalConfig.cornerRadiusDp.dp
    } else {
        tokens.radius(corner)
    }
    val shape = RoundedCornerShape(effectiveCorner)
    Box(
        modifier
            .then(if (size > 0.dp) Modifier.size(size) else Modifier)
            .clip(shape)
            .then(
                if (showBorder && bitmap != null) Modifier.border(1.dp, Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.hairline, tokens.glassBorderBottom)), shape)
                else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        val fadeMs = (420 * tokens.animationScale).toInt()
        AnimatedContent(
            targetState = bitmap,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                fadeIn(tween(fadeMs.coerceAtLeast(1))) togetherWith
                    fadeOut(tween(fadeMs.coerceAtLeast(1)))
            },
            label = "artworkCrossfade"
        ) { current ->
            if (current != null) {
                val scale = if (isGlobal) {
                    when (globalConfig.mode) {
                        GlobalArtworkDisplayMode.Fit -> ContentScale.Fit
                        GlobalArtworkDisplayMode.Fill,
                        GlobalArtworkDisplayMode.CenterCrop -> ContentScale.Crop
                    }
                } else ContentScale.Crop
                val alignment = if (isGlobal &&
                    globalConfig.mode == GlobalArtworkDisplayMode.Fill
                ) Alignment.TopCenter else Alignment.Center
                Box(
                    Modifier.fillMaxSize()
                        .then(
                            if (isGlobal &&
                                globalConfig.mode == GlobalArtworkDisplayMode.Fit
                            ) Modifier.background(tokens.surfaceVariant) else Modifier
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = current.asImageBitmap(),
                        contentDescription = song?.let { "${it.album} artwork" } ?: "Album artwork",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = scale,
                        alignment = alignment
                    )
                }
            } else {
                // Empty transparent fallback: no generated art, initials or
                // label; the surrounding glass/card shows through while
                // the artwork bounds are preserved.
                Box(Modifier.fillMaxSize())
            }
        }
    }
}

/** 2x2 collage for playlists, with graceful fallbacks. */
@Composable
fun PlaylistArtwork(songs: List<Song>, size: Dp, modifier: Modifier = Modifier) {
    val tokens = LocalIce.current
    val shape = RoundedCornerShape(tokens.radius(14.dp))
    val distinct = songs.distinctBy { it.albumId }.take(4)
    Box(
        modifier
            .then(if (size > 0.dp) Modifier.size(size) else Modifier)
            .clip(shape)
            .border(
                1.dp,
                Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.glassBorderBottom)),
                shape
            ),
        contentAlignment = Alignment.Center
    ) {
        when {
            distinct.isEmpty() -> Box(Modifier.fillMaxSize())
            distinct.size < 4 -> Artwork(distinct.first(), size, corner = 14.dp, showBorder = false)
            else -> Column {
                Row {
                    Artwork(distinct[0], size / 2, corner = 0.dp, showBorder = false)
                    Artwork(distinct[1], size / 2, corner = 0.dp, showBorder = false)
                }
                Row {
                    Artwork(distinct[2], size / 2, corner = 0.dp, showBorder = false)
                    Artwork(distinct[3], size / 2, corner = 0.dp, showBorder = false)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Song row + context menu
// ---------------------------------------------------------------------------

data class SongActions(
    val onPlayNext: (Song) -> Unit,
    val onAddToQueue: (Song) -> Unit,
    val onAddToPlaylist: (Song) -> Unit,
    val onToggleFavorite: (Song) -> Unit,
    val onLyrics: (Song) -> Unit,
    val onEdit: (Song) -> Unit,
    val onDetails: (Song) -> Unit,
    val onShare: (Song) -> Unit,
    val onViewAlbum: (Song) -> Unit,
    val onViewArtist: (Song) -> Unit,
    val onRemoveFromPlaylist: ((Song) -> Unit)? = null
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    actions: SongActions,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val tokens = LocalIce.current
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radius(18.dp)))
            .background(
                when {
                    selected -> tokens.accent.copy(alpha = 0.14f)
                    isCurrent -> tokens.accent.copy(alpha = 0.08f)
                    else -> Color.Transparent
                }
            )
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(contentAlignment = Alignment.Center) {
            Artwork(song, 52.dp, corner = 12.dp)
            if (isCurrent) {
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(tokens.radius(12.dp)))
                        .background(Color.Black.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (isPlaying) IceIcons.Pause else IceIcons.Play,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            if (selectionMode) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 4.dp, y = (-4).dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(if (selected) tokens.accent else tokens.surfaceVariant)
                        .border(1.dp, tokens.glassBorderTop, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(IceIcons.Check, contentDescription = null, tint = tokens.onAccent, modifier = Modifier.size(13.dp))
                    }
                }
            }
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                style = IceType.songTitle,
                color = if (isCurrent) tokens.accent else tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "${song.artist}  ·  ${song.album}",
                style = IceType.metadata,
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isFavorite && !selectionMode) {
            Icon(
                IceIcons.HeartFilled, contentDescription = "Favorite",
                tint = tokens.accent, modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(formatDuration(song.durationMs), style = IceType.timer, color = tokens.textTertiary)
        if (trailing != null) {
            trailing()
        } else if (!selectionMode) {
            Box {
                GlassIconButton(
                    icon = IceIcons.MoreVert,
                    description = "More actions for ${song.title}",
                    onClick = { menuOpen = true },
                    size = 40.dp, iconSize = 20.dp, glass = false,
                    tint = tokens.textSecondary
                )
                SongMenu(
                    expanded = menuOpen,
                    song = song,
                    isFavorite = isFavorite,
                    actions = actions,
                    onDismiss = { menuOpen = false }
                )
            }
        }
    }
}

@Composable
fun SongMenu(
    expanded: Boolean,
    song: Song,
    isFavorite: Boolean,
    actions: SongActions,
    onDismiss: () -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pickArtwork = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) scope.launch { ArtworkEngine.saveManual(context, song, uri) }
    }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shadowElevation = 0.dp,
        modifier = Modifier
            .background(tokens.surface, RoundedCornerShape(tokens.radius(20.dp)))
            .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(20.dp)))
    ) {
        @Composable
        fun item(icon: ImageVector, label: String, action: (Song) -> Unit) {
            DropdownMenuItem(
                text = { Text(label, style = IceType.bodyMedium, color = tokens.textPrimary) },
                leadingIcon = { Icon(icon, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
                onClick = { onDismiss(); action(song) }
            )
        }
        item(IceIcons.Next, "Play next", actions.onPlayNext)
        item(IceIcons.Queue, "Add to queue", actions.onAddToQueue)
        item(IceIcons.Playlists, "Add to playlist", actions.onAddToPlaylist)
        item(
            if (isFavorite) IceIcons.HeartFilled else IceIcons.Heart,
            if (isFavorite) "Remove from favorites" else "Add to favorites",
            actions.onToggleFavorite
        )
        item(IceIcons.Album, "View album", actions.onViewAlbum)
        item(IceIcons.Artist, "View artist", actions.onViewArtist)
        item(IceIcons.Lyrics, "Lyrics", actions.onLyrics)
        item(IceIcons.Share, "Share", actions.onShare)
        item(IceIcons.Edit, "Edit metadata", actions.onEdit)
        DropdownMenuItem(
            text = { Text("Refresh artwork", style = IceType.bodyMedium, color = tokens.textPrimary) },
            leadingIcon = { Icon(IceIcons.Sparkle, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
            onClick = {
                onDismiss()
                scope.launch { ArtworkEngine.refreshSong(context, song) }
            }
        )
        DropdownMenuItem(
            text = { Text("Choose artwork…", style = IceType.bodyMedium, color = tokens.textPrimary) },
            leadingIcon = { Icon(IceIcons.Album, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
            onClick = {
                onDismiss()
                pickArtwork.launch("image/*")
            }
        )
        if (ArtworkEngine.hasManual(context, song)) {
            DropdownMenuItem(
                text = { Text("Remove custom artwork", style = IceType.bodyMedium, color = tokens.textPrimary) },
                leadingIcon = { Icon(IceIcons.Trash, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
                onClick = {
                    onDismiss()
                    ArtworkEngine.removeManual(context, song)
                }
            )
        }
        item(IceIcons.Info, "Details", actions.onDetails)
        actions.onRemoveFromPlaylist?.let {
            item(IceIcons.Trash, "Remove from this playlist", it)
        }
    }
}

// ---------------------------------------------------------------------------
// Premium progress slider
// ---------------------------------------------------------------------------

@Composable
fun IceSlider(
    fraction: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color? = null,
    onDrag: ((Float) -> Unit)? = null,
    scope: SliderScope = SliderScope.General,
    plain: Boolean = false,
    valueFormatter: ((Float) -> String)? = null,
    defaultFraction: Float? = null,
    zeroFraction: Float? = null,
    description: String = "Slider",
    waveformSeed: Int = 0
) {
    IceConfigSlider(
        fraction = fraction,
        onSeek = onSeek,
        modifier = modifier,
        enabled = enabled,
        accent = accent,
        onDrag = onDrag,
        scope = scope,
        plain = plain,
        valueFormatter = valueFormatter,
        defaultFraction = defaultFraction,
        zeroFraction = zeroFraction,
        description = description,
        waveformSeed = waveformSeed
    )
}

/** Compact labeled slider used in settings / equalizer. */
@Composable
fun LabeledSlider(
    label: String,
    valueText: String,
    fraction: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    scope: SliderScope = SliderScope.General,
    plain: Boolean = false,
    valueFormatter: ((Float) -> String)? = null,
    defaultFraction: Float? = null,
    zeroFraction: Float? = null
) {
    val tokens = LocalIce.current
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = IceType.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f))
            Text(valueText, style = IceType.caption, color = tokens.textSecondary)
        }
        IceSlider(
            fraction = fraction, onSeek = onChange, onDrag = onChange,
            scope = scope, plain = plain, valueFormatter = valueFormatter,
            defaultFraction = defaultFraction, zeroFraction = zeroFraction,
            description = label
        )
    }
}

// ---------------------------------------------------------------------------
// Dialogs, empty states, brand
// ---------------------------------------------------------------------------

@Composable
fun IceSheet(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    content: @Composable () -> Unit
) {
    val tokens = LocalIce.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(tokens.radius(28.dp)),
            strong = true
        ) {
            Column(Modifier.padding(22.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = IceType.sectionTitle, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(subtitle, style = IceType.metadata, color = tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    GlassIconButton(IceIcons.Close, "Close", onDismiss, size = 40.dp, iconSize = 19.dp)
                }
                Spacer(Modifier.height(16.dp))
                content()
            }
        }
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val tokens = LocalIce.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 36.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        GlassSurface(shape = CircleShape) {
            Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(34.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = IceType.sectionTitle, color = tokens.textPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(7.dp))
        Text(message, style = IceType.body, color = tokens.textSecondary, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            IceButton(actionLabel, onAction)
        }
    }
}

/** ICE wordmark: crystal mark in a glass tile + spaced lettering. */
@Composable
fun IceWordmark(modifier: Modifier = Modifier, compact: Boolean = false) {
    val tokens = LocalIce.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Image(
            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_brand_mark),
            contentDescription = "ICE",
            modifier = Modifier
                .size(if (compact) 34.dp else 42.dp)
                .clip(RoundedCornerShape(tokens.radius(13.dp)))
        )
        Spacer(Modifier.width(11.dp))
        Text(
            "ICE",
            style = IceType.wordmark.copy(fontSize = if (compact) 18.sp else 22.sp),
            color = tokens.textPrimary
        )
    }
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "Unknown"
    bytes >= 1_000_000_000 -> String.format(Locale.US, "%.2f GB", bytes / 1e9)
    bytes >= 1_000_000 -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
    bytes >= 1_000 -> String.format(Locale.US, "%.0f KB", bytes / 1e3)
    else -> "$bytes B"
}
