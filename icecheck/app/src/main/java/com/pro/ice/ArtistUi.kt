package com.pro.ice

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ICE Artist Intelligence UI (v2.14): offline artist encyclopedia.
 *
 * Existing ICE glass material and theme tokens only (no shadows behind
 * glass; BLACK & WHITE and Spotify themes stay safe because every color
 * comes from [LocalIce]). Nothing here invents facts: sections render only
 * fields the core actually stored, external discography entries are never
 * shown as playable, and uncertain matches wait in the review state.
 */

// ---------------------------------------------------------------------------
// Shared bits
// ---------------------------------------------------------------------------

internal fun artistStatusLabel(status: String): String = when (status) {
    "downloaded" -> "Downloaded"
    "partial" -> "Partial"
    "manual" -> "Manual"
    "update-available" -> "Update available"
    "review" -> "Needs review"
    else -> "Not downloaded"
}

@Composable
internal fun ArtistStatusChip(status: String) {
    val tokens = LocalIce.current
    val (fg, bg) = when (status) {
        "downloaded" -> tokens.accent to tokens.accent.copy(alpha = 0.14f)
        "review", "update-available" -> tokens.danger to tokens.danger.copy(alpha = 0.14f)
        "partial", "manual" -> tokens.textPrimary to tokens.surfaceVariant
        else -> tokens.textSecondary to tokens.surfaceVariant
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(tokens.radius(999.dp)))
            .background(bg)
            .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(999.dp)))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(artistStatusLabel(status), style = IceType.caption, color = fg, maxLines = 1)
    }
}

private fun decodeSampled(bytes: ByteArray, targetPx: Int): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    // Invalid bounds: sample loop below is a no-op and decode returns null.
    // Sample by the longest side: requiring BOTH sides to exceed the
    // target left wide/tall photos (e.g. 4000x1000) decoded full-size,
    // which could OOM when scrolling to the gallery at the page bottom.
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetPx) {
        sample *= 2
    }
    BitmapFactory.decodeByteArray(
        bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample }
    )
} catch (_: Exception) {
    null
}

/** Portrait bitmap decoded off the main thread; null when none is stored. */
@Composable
internal fun rememberArtistPortrait(profile: ArtistProfile, targetPx: Int = 720): Bitmap? {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(
        initialValue = null,
        profile.id, profile.portraitFile, targetPx
    ) {
        value = withContext(Dispatchers.IO) {
            try {
                ArtistIntelligence.portraitBytes(context, profile)
                    ?.let { decodeSampled(it, targetPx) }
            } catch (_: Exception) {
                null
            }
        }
    }
    return bitmap
}

/**
 * Circular artist portrait. Falls back to a local track's artwork, then to
 * an empty glass disc with the artist glyph — never generated initials.
 */
@Composable
internal fun ArtistPortrait(
    profile: ArtistProfile,
    size: Dp,
    fallbackSong: Song? = null,
    modifier: Modifier = Modifier
) {
    val tokens = LocalIce.current
    val portrait = rememberArtistPortrait(profile, if (size >= 120.dp) 720 else 384)
    Box(
        modifier
            .then(if (size > 0.dp) Modifier.size(size) else Modifier)
            .clip(CircleShape)
            .background(tokens.glassFill)
            .border(
                1.dp,
                Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.glassBorderBottom)),
                CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        when {
            portrait != null -> Image(
                bitmap = portrait.asImageBitmap(),
                contentDescription = "Photo of ${profile.displayName}",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            fallbackSong != null -> Artwork(
                fallbackSong, size, corner = 999.dp, showBorder = false
            )
            else -> Icon(
                IceIcons.Artist, contentDescription = null,
                tint = tokens.textTertiary, modifier = Modifier.size(if (size > 0.dp) size * 0.42f else 44.dp)
            )
        }
    }
}

private fun openExternalLink(context: Context, url: String) {
    val trimmed = url.trim()
    if (trimmed.isBlank()) return
    val full = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else "https://$trimmed"
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(full)))
    } catch (_: Exception) {
    }
}

private fun formatArtistDate(epochMs: Long): String =
    if (epochMs <= 0) "" else try {
        SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(epochMs))
    } catch (_: Exception) {
        ""
    }

@Composable
private fun ArtistSection(title: String, content: @Composable () -> Unit) {
    val tokens = LocalIce.current
    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Text(
            title.uppercase(),
            style = IceType.caption.copy(letterSpacing = 1.6.sp, fontWeight = FontWeight.Bold),
            color = tokens.textTertiary,
            modifier = Modifier.padding(start = 6.dp, bottom = 9.dp)
        )
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(tokens.radius(26.dp))
        ) {
            Column(Modifier.padding(18.dp)) { content() }
        }
    }
}

@Composable
private fun ArtistFact(label: String, value: String, modifier: Modifier = Modifier) {
    val tokens = LocalIce.current
    Column(modifier.padding(vertical = 6.dp)) {
        Text(label.uppercase(), style = IceType.caption, color = tokens.textTertiary)
        Spacer(Modifier.height(3.dp))
        Text(value, style = IceType.bodyMedium, color = tokens.textPrimary)
    }
}

/** Entry row shown at the top of Library -> Artists. */
@Composable
fun ArtistProfilesEntry(onClick: () -> Unit) {
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clickable(role = Role.Button) { onClick() },
        shape = RoundedCornerShape(tokens.radius(22.dp))
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(tokens.radius(13.dp)))
                    .background(tokens.accent.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(IceIcons.Artist, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(21.dp))
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text("Artist profiles", style = IceType.songTitle, color = tokens.textPrimary)
                Text(
                    "Biographies, discography, photos — stored offline",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            Icon(IceIcons.ChevronRight, contentDescription = null, tint = tokens.textTertiary, modifier = Modifier.size(20.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// Artist profile
// ---------------------------------------------------------------------------

@Composable
fun ArtistProfileScreen(
    profile: ArtistProfile,
    songs: List<Song>,
    allProfiles: List<ArtistProfile>,
    onBack: () -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayAll: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onRefresh: () -> Unit,
    onSaveEdited: (ArtistProfile) -> Unit,
    onMerge: (String) -> Unit,
    onSplit: (String) -> Unit,
    onApplyReview: () -> Unit,
    onDismissReview: () -> Unit,
    onPlaySongs: (List<Song>) -> Unit = {},
    actions: SongActions? = null,
    favorites: Set<Long> = emptySet(),
    currentSongId: Long? = null,
    isPlaying: Boolean = false,
    playCounts: Map<Long, Int> = emptyMap(),
    busy: Boolean = false
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    var showEditor by remember(profile.id) { mutableStateOf(false) }
    var showMerge by remember(profile.id) { mutableStateOf(false) }
    var showSplit by remember(profile.id) { mutableStateOf(false) }
    var showAllTracks by remember(profile.id) { mutableStateOf(false) }
    var bioExpanded by remember(profile.id) { mutableStateOf(false) }

    val origin = listOf(profile.city, profile.country)
        .filter { it.isNotBlank() }.joinToString(", ")
    val headerMeta = listOf(origin, profile.type, profile.activeYears)
        .filter { it.isNotBlank() }.joinToString("  ·  ")
    val localAlbums = remember(songs) { songs.map { it.album }.distinct().size }
    val popular = remember(songs, playCounts) {
        songs.sortedWith(
            compareByDescending<Song> { playCounts[it.id] ?: 0 }
                .thenBy { it.album.lowercase() }
                .thenBy { it.track }
                .thenBy { it.title.lowercase() }
        )
    }
    val shownTracks = if (showAllTracks) popular else popular.take(10)

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        item(key = "header") {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
                Spacer(Modifier.weight(1f))
                if (busy) {
                    CircularProgressIndicator(
                        color = tokens.accent, modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                }
                GlassIconButton(
                    IceIcons.Edit, "Edit artist profile", { showEditor = true },
                    size = 44.dp, iconSize = 20.dp
                )
                Spacer(Modifier.width(9.dp))
                GlassIconButton(
                    IceIcons.Sparkle, "Refresh artist profile", onRefresh,
                    size = 44.dp, iconSize = 20.dp
                )
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ArtistPortrait(profile, 168.dp, fallbackSong = songs.firstOrNull())
                Spacer(Modifier.height(16.dp))
                Text(
                    profile.displayName,
                    style = IceType.screenTitle.copy(fontSize = 27.sp),
                    color = tokens.textPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                if (profile.aliases.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Also known as ${profile.aliases.joinToString(", ")}",
                        style = IceType.metadata, color = tokens.textSecondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
                if (headerMeta.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(headerMeta, style = IceType.bodyMedium, color = tokens.textSecondary)
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ArtistStatusChip(profile.status)
                    Text(
                        "${songs.size} local songs · $localAlbums albums",
                        style = IceType.caption, color = tokens.textTertiary
                    )
                }
                if (profile.genres.isNotEmpty() || profile.styles.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        (profile.genres + profile.styles).distinct()
                            .joinToString("  ·  "),
                        style = IceType.metadata, color = tokens.textSecondary
                    )
                }
                if (profile.shortBio.isNotBlank()) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        profile.shortBio,
                        style = IceType.body, color = tokens.textSecondary
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IceButton(
                        "Play", onPlayAll, icon = IceIcons.Play,
                        enabled = songs.isNotEmpty()
                    )
                    IceButton(
                        "Shuffle",
                        { onPlaySongs(songs.shuffled()) },
                        icon = IceIcons.Shuffle, primary = false,
                        enabled = songs.isNotEmpty()
                    )
                }
                if (profile.status == "not-downloaded") {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "No online profile downloaded yet. Refresh fetches " +
                            "biography, discography and photos for offline use; " +
                            "your local tracks work either way.",
                        style = IceType.metadata, color = tokens.textTertiary
                    )
                }
                if (profile.lastUpdatedAt > 0) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Profile updated ${formatArtistDate(profile.lastUpdatedAt)}",
                        style = IceType.caption, color = tokens.textTertiary
                    )
                }
            }
        }

        if (profile.status == "review") {
            item(key = "review") {
                ArtistSection("Review match") {
                    Text(
                        "A possible online match for ${profile.displayName} was " +
                            "not certain enough to apply automatically. Applying " +
                            "replaces the downloaded facts with that match; your " +
                            "manual edits are kept. Dismissing keeps the current " +
                            "profile as it is.",
                        style = IceType.body, color = tokens.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        IceButton("Apply match", onApplyReview, icon = IceIcons.Check, enabled = !busy)
                        IceButton("Dismiss", onDismissReview, primary = false, enabled = !busy)
                    }
                }
            }
        }

        if (profile.biography.isNotBlank()) {
            item(key = "biography") {
                ArtistSection("Biography") {
                    val bio = profile.biography.trim()
                    val long = bio.length > 700
                    Text(
                        if (long && !bioExpanded) bio.take(700).trimEnd() + "…" else bio,
                        style = IceType.body, color = tokens.textSecondary
                    )
                    if (long) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (bioExpanded) "Show less" else "Read more",
                            style = IceType.label, color = tokens.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(role = Role.Button) { bioExpanded = !bioExpanded }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        val facts = buildList {
            if (profile.type.isNotBlank()) add("Type" to profile.type)
            if (profile.country.isNotBlank()) add("Country" to profile.country)
            if (profile.city.isNotBlank()) add("City" to profile.city)
            if (profile.birthDate.isNotBlank()) add("Born" to profile.birthDate)
            if (profile.formationDate.isNotBlank()) add("Formed" to profile.formationDate)
            if (profile.deathDate.isNotBlank()) add("Died" to profile.deathDate)
            if (profile.activeYears.isNotBlank()) add("Active years" to profile.activeYears)
            if (profile.instruments.isNotEmpty()) {
                add("Instruments" to profile.instruments.joinToString(", "))
            }
            if (profile.languages.isNotEmpty()) {
                add("Languages" to profile.languages.joinToString(", "))
            }
            if (profile.labels.isNotEmpty()) add("Labels" to profile.labels.joinToString(", "))
            if (profile.genres.isNotEmpty()) add("Genres" to profile.genres.joinToString(", "))
        }
        if (facts.isNotEmpty() || profile.website.isNotBlank() ||
            profile.socialLinks.isNotEmpty() || profile.notes.isNotBlank()
        ) {
            item(key = "facts") {
                ArtistSection("Facts") {
                    facts.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth()) {
                            ArtistFact(pair[0].first, pair[0].second, Modifier.weight(1f))
                            if (pair.size > 1) {
                                ArtistFact(pair[1].first, pair[1].second, Modifier.weight(1f))
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    if (profile.website.isNotBlank()) {
                        ArtistLinkRow("Website", profile.website) {
                            openExternalLink(context, profile.website)
                        }
                    }
                    profile.socialLinks.entries.sortedBy { it.key.lowercase() }
                        .forEach { (label, url) ->
                            ArtistLinkRow(label, url) { openExternalLink(context, url) }
                        }
                    if (profile.notes.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Your notes", style = IceType.caption, color = tokens.textTertiary)
                        Spacer(Modifier.height(3.dp))
                        Text(profile.notes, style = IceType.body, color = tokens.textSecondary)
                    }
                }
            }
        }

        if (songs.isNotEmpty()) {
            item(key = "tracks-header") {
                SectionHeader(
                    "In your library",
                    modifier = Modifier.padding(start = 24.dp, end = 18.dp, top = 14.dp, bottom = 4.dp),
                    actionLabel = if (popular.size > 10) {
                        if (showAllTracks) "Show less" else "Show all ${popular.size}"
                    } else null,
                    onAction = if (popular.size > 10) {
                        { showAllTracks = !showAllTracks }
                    } else null
                )
            }
            items(shownTracks, key = { "track-${it.id}" }) { song ->
                Box(Modifier.padding(horizontal = 10.dp)) {
                    if (actions != null) {
                        SongRow(
                            song = song,
                            isCurrent = song.id == currentSongId,
                            isPlaying = isPlaying,
                            isFavorite = song.id in favorites,
                            actions = actions,
                            onClick = { onPlaySong(song) }
                        )
                    } else {
                        ArtistTrackRow(song) { onPlaySong(song) }
                    }
                }
            }
        }

        if (profile.discography.isNotEmpty()) {
            val sections = artistDiscographySections(profile.discography)
            sections.forEach { (title, releases) ->
                item(key = "disco-$title") {
                    SectionHeader(
                        title,
                        modifier = Modifier.padding(start = 24.dp, end = 18.dp, top = 16.dp, bottom = 4.dp)
                    )
                }
                items(releases.withIndex().toList(), key = { (index, release) ->
                        "release-$title-$index-${release.title}-${release.year}-${release.mbid}"
                    }) { (_, release) ->
                    ArtistReleaseRow(
                        release = release,
                        localSongs = songs.filter {
                            it.album.equals(release.localAlbum, true) ||
                                it.album.equals(release.title, true)
                        },
                        onPlayLocal = { onPlaySongs(it) }
                    )
                }
            }
            item(key = "disco-note") {
                Text(
                    "External releases are discography information only — ICE " +
                        "never downloads or plays music you do not have.",
                    style = IceType.metadata, color = tokens.textTertiary,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
                )
            }
        }

        if (profile.galleryFiles.isNotEmpty()) {
            item(key = "gallery") {
                ArtistSection("Gallery") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(profile.galleryFiles.take(8)) { path ->
                            ArtistGalleryImage(path, profile.displayName)
                        }
                    }
                }
            }
        }

        if (profile.related.isNotEmpty()) {
            item(key = "related-header") {
                SectionHeader(
                    "Related artists",
                    modifier = Modifier.padding(start = 24.dp, end = 18.dp, top = 16.dp, bottom = 4.dp)
                )
            }
            items(profile.related.withIndex().toList(), key = { (index, related) ->
                    "related-$index-${related.artistId}-${related.name}"
                }) { (_, related) ->
                val relatedProfile = allProfiles.firstOrNull {
                    (related.artistId.isNotBlank() && it.id == related.artistId) ||
                        it.displayName.equals(related.name, true)
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .clip(RoundedCornerShape(tokens.radius(18.dp)))
                        .clickable(role = Role.Button) {
                            onOpenArtist(
                                related.artistId.ifBlank { relatedProfile?.id ?: related.name }
                            )
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (relatedProfile != null) {
                        ArtistPortrait(relatedProfile, 54.dp)
                    } else {
                        Box(
                            Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(tokens.glassFill)
                                .border(1.dp, tokens.hairline, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                IceIcons.Artist, contentDescription = null,
                                tint = tokens.textTertiary, modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(13.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            related.name, style = IceType.songTitle,
                            color = tokens.textPrimary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (related.relation.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                related.relation, style = IceType.metadata,
                                color = tokens.textSecondary, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        IceIcons.ChevronRight, contentDescription = null,
                        tint = tokens.textTertiary, modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        item(key = "manage") {
            ArtistSection("Manage profile") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IceButton("Edit profile", { showEditor = true }, modifier = Modifier.weight(1f), icon = IceIcons.Edit, primary = false)
                    IceButton("Refresh online", onRefresh, modifier = Modifier.weight(1f), primary = false, enabled = !busy)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IceButton(
                        "Merge another…", { showMerge = true }, primary = false,
                        enabled = allProfiles.any { it.id != profile.id }
                    )
                    IceButton("Split profile…", { showSplit = true }, primary = false)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Merge folds a duplicate profile into this one. Split " +
                        "separates tracks credited to a different artist who " +
                        "shares this name. Local music files are never changed.",
                    style = IceType.metadata, color = tokens.textTertiary
                )
            }
        }

        if (profile.sources.isNotEmpty()) {
            item(key = "sources") {
                ArtistSection("Sources & attribution") {
                    profile.sources.forEachIndexed { index, source ->
                        if (index > 0) Spacer(Modifier.height(12.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(tokens.radius(14.dp)))
                                .then(
                                    if (source.url.isNotBlank()) {
                                        Modifier.clickable(role = Role.Button) {
                                            openExternalLink(context, source.url)
                                        }
                                    } else Modifier
                                )
                                .padding(vertical = 4.dp)
                        ) {
                            Text(
                                source.provider.ifBlank { "Source" },
                                style = IceType.bodyMedium, color = tokens.textPrimary
                            )
                            val detail = listOf(
                                source.attribution, source.license,
                                formatArtistDate(source.retrievedAt)
                                    .takeIf { it.isNotBlank() }
                                    ?.let { "retrieved $it" } ?: ""
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            if (detail.isNotBlank()) {
                                Text(detail, style = IceType.metadata, color = tokens.textSecondary)
                            }
                            if (source.url.isNotBlank()) {
                                Text(
                                    source.url, style = IceType.caption,
                                    color = tokens.accent, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        ArtistEditorSheet(
            profile = profile,
            onDismiss = { showEditor = false },
            onSave = { edited ->
                showEditor = false
                onSaveEdited(edited)
            }
        )
    }
    if (showMerge) {
        ArtistMergeSheet(
            profile = profile,
            others = allProfiles.filter { it.id != profile.id }
                .sortedBy { it.displayName.lowercase() },
            onDismiss = { showMerge = false },
            onMerge = { otherId ->
                showMerge = false
                onMerge(otherId)
            }
        )
    }
    if (showSplit) {
        ArtistSplitSheet(
            profile = profile,
            onDismiss = { showSplit = false },
            onSplit = { newName ->
                showSplit = false
                onSplit(newName)
            }
        )
    }
}

@Composable
private fun ArtistLinkRow(label: String, url: String, onClick: () -> Unit) {
    val tokens = LocalIce.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radius(14.dp)))
            .clickable(role = Role.Button) { onClick() }
            .padding(vertical = 8.dp)
            .semantics { contentDescription = "Open $label" },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = IceType.bodyMedium, color = tokens.textPrimary, maxLines = 1)
            Text(
                url, style = IceType.caption, color = tokens.accent,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            IceIcons.ChevronRight, contentDescription = null,
            tint = tokens.textTertiary, modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun ArtistTrackRow(song: Song, onClick: () -> Unit) {
    val tokens = LocalIce.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radius(18.dp)))
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(song, 52.dp, corner = 12.dp)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title, style = IceType.songTitle, color = tokens.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                song.album, style = IceType.metadata, color = tokens.textSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Text(formatDuration(song.durationMs), style = IceType.timer, color = tokens.textTertiary)
        Spacer(Modifier.width(8.dp))
        Icon(IceIcons.Play, contentDescription = "Play ${song.title}", tint = tokens.accent, modifier = Modifier.size(20.dp))
    }
}

private fun artistDiscographySections(
    discography: List<ArtistRelease>
): List<Pair<String, List<ArtistRelease>>> {
    fun bucket(release: ArtistRelease): String {
        val type = release.type.lowercase()
        return when {
            type.contains("compilation") -> "Compilations"
            type == "ep" || type.contains(" ep") || type.startsWith("ep ") -> "EPs"
            type.contains("single") -> "Singles"
            type.contains("album") || type.isBlank() -> "Albums"
            else -> "Other releases"
        }
    }
    val order = listOf("Albums", "EPs", "Singles", "Compilations", "Other releases")
    val grouped = discography.groupBy { bucket(it) }
    return order.mapNotNull { title ->
        grouped[title]?.let { releases ->
            title to releases.sortedWith(
                compareByDescending<ArtistRelease> { it.year }
                    .thenBy { it.title.lowercase() }
            )
        }
    }
}

@Composable
private fun ArtistReleaseRow(
    release: ArtistRelease,
    localSongs: List<Song>,
    onPlayLocal: (List<Song>) -> Unit
) {
    val tokens = LocalIce.current
    val isLocal = release.localTrackCount > 0 || localSongs.isNotEmpty()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .clip(RoundedCornerShape(tokens.radius(18.dp)))
            .then(
                if (isLocal && localSongs.isNotEmpty()) {
                    Modifier.clickable(role = Role.Button) {
                        onPlayLocal(
                            localSongs.sortedWith(
                                compareBy<Song> { it.track }.thenBy { it.title.lowercase() }
                            )
                        )
                    }
                } else Modifier
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (localSongs.isNotEmpty()) {
            Artwork(localSongs.first(), 54.dp, corner = 13.dp)
        } else {
            Box(
                Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(tokens.radius(13.dp)))
                    .background(tokens.glassFill)
                    .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(13.dp))),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    IceIcons.Album, contentDescription = null,
                    tint = tokens.textTertiary, modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                release.title, style = IceType.songTitle, color = tokens.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                listOf(
                    release.year.takeIf { it > 0 }?.toString() ?: "",
                    release.type,
                    if (isLocal) {
                        val count = maxOf(release.localTrackCount, localSongs.size)
                        "$count local tracks"
                    } else ""
                ).filter { it.isNotBlank() }.joinToString("  ·  "),
                style = IceType.metadata, color = tokens.textSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(tokens.radius(999.dp)))
                .background(
                    if (isLocal) tokens.accent.copy(alpha = 0.14f)
                    else tokens.surfaceVariant
                )
                .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(999.dp)))
                .padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            Text(
                if (isLocal) "Local" else "External",
                style = IceType.caption,
                color = if (isLocal) tokens.accent else tokens.textSecondary,
                maxLines = 1
            )
        }
        if (isLocal && localSongs.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Icon(
                IceIcons.Play, contentDescription = "Play ${release.title}",
                tint = tokens.accent, modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ArtistGalleryImage(path: String, artistName: String) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) {
            try {
                (PermanentMusicMetadataManager.readPermanent(context, path)
                    ?: if ('/' !in path) {
                        PermanentMusicMetadataManager.readPermanent(
                            context, "artwork/$path"
                        )
                    } else null)
                    ?.let { decodeSampled(it, 640) }
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(
        Modifier
            .size(150.dp)
            .clip(RoundedCornerShape(tokens.radius(20.dp)))
            .background(tokens.glassFill)
            .border(
                1.dp,
                Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.glassBorderBottom)),
                RoundedCornerShape(tokens.radius(20.dp))
            ),
        contentAlignment = Alignment.Center
    ) {
        val current = bitmap
        if (current != null) {
            Image(
                bitmap = current.asImageBitmap(),
                contentDescription = "Photo of $artistName",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                IceIcons.Artist, contentDescription = null,
                tint = tokens.textTertiary, modifier = Modifier.size(34.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Editor, merge, split
// ---------------------------------------------------------------------------

/**
 * Manual profile editor. Every field the user actually changes is recorded
 * in [ArtistProfile.userEditedFields] so online refreshes never overwrite
 * it; a never-downloaded profile becomes "manual".
 */
@Composable
fun ArtistEditorSheet(
    profile: ArtistProfile,
    onDismiss: () -> Unit,
    onSave: (ArtistProfile) -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var displayName by remember(profile.id) { mutableStateOf(profile.displayName) }
    var biography by remember(profile.id) { mutableStateOf(profile.biography) }
    var country by remember(profile.id) { mutableStateOf(profile.country) }
    var city by remember(profile.id) { mutableStateOf(profile.city) }
    var genres by remember(profile.id) {
        mutableStateOf(profile.genres.joinToString(", "))
    }
    var activeYears by remember(profile.id) { mutableStateOf(profile.activeYears) }
    var website by remember(profile.id) { mutableStateOf(profile.website) }
    var socialLines by remember(profile.id) {
        mutableStateOf(
            profile.socialLinks.entries.sortedBy { it.key.lowercase() }
                .joinToString("\n") { "${it.key}: ${it.value}" }
        )
    }
    var notes by remember(profile.id) { mutableStateOf(profile.notes) }
    var pickedPhoto by remember(profile.id) { mutableStateOf<ByteArray?>(null) }
    var photoMessage by remember(profile.id) { mutableStateOf("") }
    var saving by remember(profile.id) { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            val data = input.readBytes()
                            if (data.size > 16 * 1024 * 1024) null else data
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
                if (bytes == null || decodeSampled(bytes, 256) == null) {
                    photoMessage = "That image could not be read; the current photo is unchanged."
                } else {
                    pickedPhoto = bytes
                    photoMessage = "New photo ready — it is stored when you save."
                }
            }
        }
    }

    IceSheet(
        title = "Edit artist profile",
        subtitle = "Manual edits are never overwritten by online refreshes",
        onDismiss = onDismiss
    ) {
        Column(
            Modifier
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val picked = pickedPhoto
                if (picked != null) {
                    val preview = remember(picked) { decodeSampled(picked, 384) }
                    Box(
                        Modifier.size(76.dp).clip(CircleShape)
                            .background(tokens.glassFill)
                            .border(1.dp, tokens.hairline, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (preview != null) {
                            Image(
                                bitmap = preview.asImageBitmap(),
                                contentDescription = "New photo of ${profile.displayName}",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                } else {
                    ArtistPortrait(profile, 76.dp)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    IceButton(
                        "Choose photo", { photoPicker.launch("image/*") },
                        primary = false
                    )
                    if (photoMessage.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(photoMessage, style = IceType.metadata, color = tokens.textSecondary)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            IceTextField(displayName, { displayName = it }, "Display name")
            Spacer(Modifier.height(12.dp))
            IceTextField(
                biography, { biography = it }, "Biography",
                singleLine = false, minLines = 4, maxLines = 10
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IceTextField(country, { country = it }, "Country", Modifier.weight(1f))
                IceTextField(city, { city = it }, "City", Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            IceTextField(genres, { genres = it }, "Genres (comma separated)")
            Spacer(Modifier.height(12.dp))
            IceTextField(activeYears, { activeYears = it }, "Active years (e.g. 1998–present)")
            Spacer(Modifier.height(12.dp))
            IceTextField(website, { website = it }, "Website")
            Spacer(Modifier.height(12.dp))
            IceTextField(
                socialLines, { socialLines = it },
                "Social links — one per line: Label: https://…",
                singleLine = false, minLines = 2, maxLines = 6
            )
            Spacer(Modifier.height(12.dp))
            IceTextField(
                notes, { notes = it }, "Your notes",
                singleLine = false, minLines = 2, maxLines = 6
            )
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton(
                "Save profile",
                {
                    if (saving) return@IceButton
                    saving = true
                    scope.launch {
                        val edited = profile.userEditedFields.toMutableSet()
                        fun track(field: String, changed: Boolean) {
                            if (changed) edited += field
                        }
                        val newGenres = genres.split(",")
                            .map { it.trim() }.filter { it.isNotEmpty() }
                            .distinctBy { it.lowercase() }
                        val newSocial = parseArtistSocialLines(socialLines)
                        track("displayName", displayName.trim() != profile.displayName)
                        track("biography", biography.trim() != profile.biography)
                        track("country", country.trim() != profile.country)
                        track("city", city.trim() != profile.city)
                        track("genres", newGenres != profile.genres)
                        track("activeYears", activeYears.trim() != profile.activeYears)
                        track("website", website.trim() != profile.website)
                        track("socialLinks", newSocial != profile.socialLinks)
                        track("notes", notes.trim() != profile.notes)

                        var portraitFile = profile.portraitFile
                        val photo = pickedPhoto
                        if (photo != null) {
                            val logicalPath = "artwork/artist-${profile.id}.jpg"
                            val written = withContext(Dispatchers.IO) {
                                try {
                                    PermanentMusicMetadataManager.writePermanent(
                                        context, logicalPath, photo
                                    )
                                } catch (_: Exception) {
                                    false
                                }
                            }
                            if (written) {
                                // Core stores the bare permanent-artwork
                                // file name; bytes live under artwork/.
                                portraitFile = "artist-${profile.id}.jpg"
                                edited += "portraitFile"
                            } else {
                                photoMessage =
                                    "The photo could not be stored; other edits were saved."
                            }
                        }
                        onSave(
                            profile.copy(
                                displayName = displayName.trim()
                                    .ifBlank { profile.displayName },
                                biography = biography.trim(),
                                country = country.trim(),
                                city = city.trim(),
                                genres = newGenres,
                                activeYears = activeYears.trim(),
                                website = website.trim(),
                                socialLinks = newSocial,
                                notes = notes.trim(),
                                portraitFile = portraitFile,
                                userEditedFields = edited,
                                status = if (profile.status == "not-downloaded") {
                                    "manual"
                                } else profile.status
                            )
                        )
                        saving = false
                    }
                },
                icon = IceIcons.Check,
                enabled = !saving && displayName.isNotBlank()
            )
            IceButton("Cancel", onDismiss, primary = false, enabled = !saving)
        }
    }
}

private fun parseArtistSocialLines(text: String): Map<String, String> {
    val result = linkedMapOf<String, String>()
    text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        val labelled = Regex("^([^:]{1,40}):\\s+(https?://\\S+)$").matchEntire(line)
        when {
            labelled != null -> result[labelled.groupValues[1].trim()] =
                labelled.groupValues[2].trim()
            line.startsWith("http://") || line.startsWith("https://") -> {
                val host = try {
                    Uri.parse(line).host?.removePrefix("www.") ?: "Link"
                } catch (_: Exception) {
                    "Link"
                }
                var label = host
                var suffix = 2
                while (label in result) label = "$host ${suffix++}"
                result[label] = line
            }
            else -> {
                // Keep unrecognised lines rather than silently dropping
                // something the user typed.
                var label = "Link"
                var suffix = 2
                while (label in result) label = "Link ${suffix++}"
                result[label] = line
            }
        }
    }
    return result
}

@Composable
private fun ArtistMergeSheet(
    profile: ArtistProfile,
    others: List<ArtistProfile>,
    onDismiss: () -> Unit,
    onMerge: (String) -> Unit
) {
    val tokens = LocalIce.current
    var query by remember(profile.id) { mutableStateOf("") }
    var selected by remember(profile.id) { mutableStateOf<ArtistProfile?>(null) }
    val shown = remember(others, query) {
        if (query.isBlank()) others else ArtistCore.searchProfiles(others, query)
    }
    IceSheet(
        title = "Merge into ${profile.displayName}",
        subtitle = "The other profile is removed; local tracks stay",
        onDismiss = onDismiss
    ) {
        IceTextField(query, { query = it }, "Search profiles")
        Spacer(Modifier.height(12.dp))
        LazyColumn(Modifier.heightIn(max = 320.dp)) {
            items(shown, key = { it.id }) { other ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(tokens.radius(16.dp)))
                        .background(
                            if (selected?.id == other.id) {
                                tokens.accent.copy(alpha = 0.12f)
                            } else tokens.glassFill
                        )
                        .clickable(role = Role.Button) { selected = other }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ArtistPortrait(other, 46.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            other.displayName, style = IceType.bodyMedium,
                            color = tokens.textPrimary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${other.localTrackCount} local songs · " +
                                artistStatusLabel(other.status),
                            style = IceType.metadata, color = tokens.textSecondary
                        )
                    }
                    if (selected?.id == other.id) {
                        Icon(
                            IceIcons.Check, contentDescription = "Selected",
                            tint = tokens.accent, modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (shown.isEmpty()) {
            Text(
                "No other artist profiles match.",
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton(
                "Merge profile",
                { selected?.let { onMerge(it.id) } },
                enabled = selected != null
            )
            IceButton("Cancel", onDismiss, primary = false)
        }
    }
}

@Composable
private fun ArtistSplitSheet(
    profile: ArtistProfile,
    onDismiss: () -> Unit,
    onSplit: (String) -> Unit
) {
    val tokens = LocalIce.current
    var newName by remember(profile.id) { mutableStateOf("") }
    IceSheet(
        title = "Split ${profile.displayName}",
        subtitle = "For two different artists sharing one name",
        onDismiss = onDismiss
    ) {
        Text(
            "Creates a separate profile under the new name so its biography, " +
                "discography and photo can be downloaded independently. " +
                "Nothing in your music files is renamed.",
            style = IceType.body, color = tokens.textSecondary
        )
        Spacer(Modifier.height(14.dp))
        IceTextField(newName, { newName = it }, "New artist name")
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton(
                "Split profile",
                { onSplit(newName.trim()) },
                enabled = newName.isNotBlank() &&
                    !newName.trim().equals(profile.displayName, true)
            )
            IceButton("Cancel", onDismiss, primary = false)
        }
    }
}

// ---------------------------------------------------------------------------
// Browse all profiles
// ---------------------------------------------------------------------------

@Composable
fun ArtistsBrowseScreen(
    profiles: List<ArtistProfile>,
    songs: List<Song> = emptyList(),
    onBack: () -> Unit,
    onOpenArtist: (String) -> Unit
) {
    val tokens = LocalIce.current
    var query by remember { mutableStateOf("") }
    var sortByTracks by remember { mutableStateOf(true) }
    var grid by remember { mutableStateOf(false) }

    val fallbackSongs = remember(songs) {
        val map = HashMap<String, Song>()
        songs.forEach { song ->
            ArtistCore.splitArtists(song.artist).forEach { part ->
                map.putIfAbsent(ArtistCore.artistIdFor(part), song)
                map.putIfAbsent(part.lowercase(), song)
            }
        }
        map
    }
    val shown = remember(profiles, query, sortByTracks) {
        val filtered = if (query.isBlank()) profiles
        else ArtistCore.searchProfiles(profiles, query)
        if (sortByTracks) {
            filtered.sortedWith(
                compareByDescending<ArtistProfile> { it.localTrackCount }
                    .thenBy { it.displayName.lowercase() }
            )
        } else {
            filtered.sortedBy { it.displayName.lowercase() }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Artist profiles", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "${profiles.size} profiles · " +
                        "${profiles.count { it.status == "downloaded" }} downloaded · " +
                        "${profiles.count { it.status == "review" }} to review",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            GlassIconButton(
                IceIcons.Grid, "Grid view", { grid = true },
                size = 42.dp, iconSize = 19.dp, active = grid
            )
            Spacer(Modifier.width(8.dp))
            GlassIconButton(
                IceIcons.ListIcon, "List view", { grid = false },
                size = 42.dp, iconSize = 19.dp, active = !grid
            )
        }
        Box(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
            IceTextField(query, { query = it }, "Search name, alias, genre, country")
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                IceChip("Most tracks", selected = sortByTracks, onClick = { sortByTracks = true })
            }
            item {
                IceChip("Name", selected = !sortByTracks, onClick = { sortByTracks = false })
            }
        }
        if (shown.isEmpty()) {
            EmptyState(
                IceIcons.Artist,
                if (profiles.isEmpty()) "No artist profiles yet" else "No matching artists",
                if (profiles.isEmpty()) {
                    "Profiles are created from your library automatically; " +
                        "scan from Settings → Artist Intelligence if needed."
                } else {
                    "Try a different name, alias, genre or country."
                }
            )
        } else if (grid) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 150.dp),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                gridItems(shown, key = { it.id }) { profile ->
                    Column(
                        Modifier.clickable(role = Role.Button) { onOpenArtist(profile.id) },
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ArtistPortrait(
                            profile, 132.dp,
                            fallbackSong = fallbackSongs[profile.id]
                                ?: fallbackSongs[profile.displayName.lowercase()],
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                        )
                        Spacer(Modifier.height(9.dp))
                        Text(
                            profile.displayName,
                            style = IceType.songTitle.copy(fontSize = 14.sp),
                            color = tokens.textPrimary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${profile.localTrackCount} songs · " +
                                artistStatusLabel(profile.status),
                            style = IceType.caption, color = tokens.textTertiary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 28.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(shown, key = { it.id }) { profile ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(tokens.radius(18.dp)))
                            .clickable(role = Role.Button) { onOpenArtist(profile.id) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtistPortrait(
                            profile, 54.dp,
                            fallbackSong = fallbackSongs[profile.id]
                                ?: fallbackSongs[profile.displayName.lowercase()]
                        )
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                profile.displayName, style = IceType.songTitle,
                                color = tokens.textPrimary, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                listOf(
                                    "${profile.localTrackCount} songs",
                                    profile.country,
                                    profile.genres.firstOrNull() ?: ""
                                ).filter { it.isNotBlank() }.joinToString("  ·  "),
                                style = IceType.metadata, color = tokens.textSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        ArtistStatusChip(profile.status)
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            IceIcons.ChevronRight, contentDescription = null,
                            tint = tokens.textTertiary, modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Settings -> Artist Intelligence
// ---------------------------------------------------------------------------

@Composable
fun ArtistIntelligenceSettingsScreen(
    songs: List<Song>,
    onBack: () -> Unit,
    onOpenArtist: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    val profiles by ArtistIntelligence.profiles.collectAsState()
    val busy by ArtistIntelligence.busy.collectAsState()
    val coreMessage by ArtistIntelligence.message.collectAsState()

    var autoDownload by remember { mutableStateOf(ArtistPrefs.autoDownload(context)) }
    var autoPhotos by remember { mutableStateOf(ArtistPrefs.autoPhotos(context)) }
    var downloadBio by remember { mutableStateOf(ArtistPrefs.downloadBio(context)) }
    var downloadDiscography by remember {
        mutableStateOf(ArtistPrefs.downloadDiscography(context))
    }
    var wifiOnly by remember { mutableStateOf(ArtistPrefs.wifiOnly(context)) }
    var imageQuality by remember { mutableStateOf(ArtistPrefs.imageQuality(context)) }
    var updateMode by remember { mutableStateOf(ArtistPrefs.updateMode(context)) }
    var storageBytes by remember { mutableStateOf<Long?>(null) }
    var localMessage by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }

    suspend fun refreshStorage() {
        storageBytes = try {
            ArtistIntelligence.storageBytes(context)
        } catch (_: Exception) {
            null
        }
    }

    LaunchedEffect(Unit) {
        try {
            ArtistIntelligence.loadAll(context)
        } catch (_: Exception) {
        }
        refreshStorage()
    }
    LaunchedEffect(busy) {
        if (!busy) refreshStorage()
    }

    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            working = true
            scope.launch {
                val ok = try {
                    ArtistIntelligence.exportProfiles(context, uri)
                } catch (_: Exception) {
                    false
                }
                localMessage = if (ok) {
                    "Artist profiles exported (${profiles.size} profiles)."
                } else {
                    "Export failed — nothing was written."
                }
                working = false
            }
        }
    }
    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            working = true
            scope.launch {
                val count = try {
                    ArtistIntelligence.importProfiles(context, uri)
                } catch (_: Exception) {
                    -1
                }
                localMessage = when {
                    count > 0 -> "Imported $count artist profiles."
                    count == 0 -> "No profiles were imported from that file."
                    else -> "That file could not be imported as artist profiles."
                }
                refreshStorage()
                working = false
            }
        }
    }

    val reviewQueue = profiles.filter { it.status == "review" }
    val statusOrder = listOf(
        "downloaded", "partial", "manual", "update-available", "review", "not-downloaded"
    )

    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Artist Intelligence", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "Offline artist encyclopedia",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
        }

        ArtistSection("Profiles") {
            Text(
                "ICE builds an offline profile for every artist in your " +
                    "library — biography, facts, discography, related artists " +
                    "and photos from MusicBrainz, Wikidata and Wikipedia where " +
                    "available, with sources credited on each profile. " +
                    "Uncertain matches are never applied silently; they wait " +
                    "for your review. Manual edits are never overwritten.",
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "${profiles.size} profiles",
                style = IceType.bodyMedium, color = tokens.textPrimary
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(statusOrder.filter { status ->
                    profiles.any { it.status == status }
                }) { status ->
                    IceChip(
                        "${artistStatusLabel(status)}: " +
                            profiles.count { it.status == status },
                        selected = status == "review",
                        onClick = {}
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Stored in ${PermanentMusicMetadataManager.locationLabel(context)}" +
                    (storageBytes?.let { " · ${formatBytes(it)} used" } ?: ""),
                style = IceType.metadata, color = tokens.textSecondary
            )
            if (busy || working) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = tokens.accent,
                    trackColor = tokens.surfaceVariant
                )
            }
            val shownMessage = localMessage.ifBlank { coreMessage }
            if (shownMessage.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(shownMessage, style = IceType.body, color = tokens.textSecondary)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton(
                    "Scan library",
                    {
                        working = true
                        scope.launch {
                            try {
                                ArtistIntelligence.syncFromLibrary(context, songs)
                                localMessage =
                                    "Library scanned — every artist now has a profile."
                            } catch (_: Exception) {
                                localMessage = "Library scan could not finish."
                            }
                            refreshStorage()
                            working = false
                        }
                    },
                    enabled = !busy && !working
                )
                IceButton(
                    "Refresh missing",
                    {
                        working = true
                        scope.launch {
                            try {
                                ArtistIntelligence.refreshMissing(context, songs)
                                localMessage = "Missing profiles refreshed."
                            } catch (_: Exception) {
                                localMessage = "Refresh could not finish."
                            }
                            refreshStorage()
                            working = false
                        }
                    },
                    primary = false,
                    enabled = !busy && !working
                )
            }
            Spacer(Modifier.height(10.dp))
            IceButton(
                "Queue background update",
                {
                    try {
                        ArtistIntelligence.enqueue(context)
                        localMessage =
                            "Background update queued. It runs when the " +
                                "network allows and survives closing ICE."
                    } catch (_: Exception) {
                        localMessage = "Background update could not be queued."
                    }
                },
                primary = false,
                enabled = !busy && !working
            )
        }

        ArtistSection("Downloads") {
            ArtistToggle(
                "Automatically download profiles",
                "Fetch missing artist profiles in the background",
                autoDownload
            ) {
                autoDownload = it
                ArtistPrefs.setAutoDownload(context, it)
            }
            ArtistToggle(
                "Download photos",
                "Artist portraits and gallery images for offline viewing",
                autoPhotos
            ) {
                autoPhotos = it
                ArtistPrefs.setAutoPhotos(context, it)
            }
            ArtistToggle(
                "Download biographies",
                "Biography and short summary text",
                downloadBio
            ) {
                downloadBio = it
                ArtistPrefs.setDownloadBio(context, it)
            }
            ArtistToggle(
                "Download discography",
                "Albums, EPs, singles and compilations, matched to your library",
                downloadDiscography
            ) {
                downloadDiscography = it
                ArtistPrefs.setDownloadDiscography(context, it)
            }
            ArtistToggle(
                "Wi-Fi only",
                "Profile downloads and background updates wait for Wi-Fi",
                wifiOnly
            ) {
                wifiOnly = it
                ArtistPrefs.setWifiOnly(context, it)
            }
            Spacer(Modifier.height(8.dp))
            Text("Photo quality", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(300 to "300 px", 600 to "600 px", 1000 to "1000 px")
                    .forEach { (px, label) ->
                        IceChip(label, selected = imageQuality == px, onClick = {
                            imageQuality = px
                            ArtistPrefs.setImageQuality(context, px)
                        })
                    }
            }
            Spacer(Modifier.height(14.dp))
            Text("Profile updates", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(
                    listOf(
                        "new" to "New artists",
                        "periodic" to "Periodic",
                        "wifi" to "On Wi-Fi",
                        "manual" to "Manual only"
                    )
                ) { (id, label) ->
                    IceChip(label, selected = updateMode == id, onClick = {
                        updateMode = id
                        ArtistPrefs.setUpdateMode(context, id)
                    })
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Updates never replace fields you edited yourself.",
                style = IceType.metadata, color = tokens.textTertiary
            )
        }

        if (reviewQueue.isNotEmpty()) {
            ArtistSection("Review queue (${reviewQueue.size})") {
                Text(
                    "These artists have a possible online match that was not " +
                        "certain enough to apply automatically.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(10.dp))
                reviewQueue.forEach { profile ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(tokens.radius(16.dp)))
                            .clickable(role = Role.Button) { onOpenArtist(profile.id) }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtistPortrait(profile, 48.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                profile.displayName, style = IceType.bodyMedium,
                                color = tokens.textPrimary, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${profile.localTrackCount} local songs · tap to review",
                                style = IceType.metadata, color = tokens.textSecondary
                            )
                        }
                        ArtistStatusChip(profile.status)
                    }
                }
            }
        }

        ArtistSection("Backup & storage") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton(
                    "Export profiles",
                    { exportPicker.launch("ice-artist-profiles.json") },
                    primary = false, enabled = !busy && !working
                )
                IceButton(
                    "Import profiles",
                    {
                        importPicker.launch(
                            arrayOf("application/json", "application/octet-stream")
                        )
                    },
                    primary = false, enabled = !busy && !working
                )
            }
            Spacer(Modifier.height(12.dp))
            IceButton(
                "Clear online cache",
                {
                    working = true
                    scope.launch {
                        try {
                            ArtistIntelligence.clearOnlineCache(context)
                            localMessage =
                                "Artist thumbnail cache cleared. Downloaded " +
                                    "profiles and photos in permanent storage " +
                                    "are kept for offline use."
                        } catch (_: Exception) {
                            localMessage = "Online cache could not be cleared."
                        }
                        refreshStorage()
                        working = false
                    }
                },
                primary = false, danger = true,
                enabled = !busy && !working
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Clearing removes only the temporary thumbnail cache. " +
                    "Downloaded profiles, biographies and photos stay in " +
                    "permanent storage so they keep working offline.",
                style = IceType.metadata, color = tokens.textTertiary
            )
        }
    }
}

@Composable
private fun ArtistToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 9.dp),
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
