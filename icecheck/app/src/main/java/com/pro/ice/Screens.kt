package com.pro.ice

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.roundToInt

enum class Destination(val label: String) {
    Home("Home"), Library("Library"), Search("Search"), Discover("Discover"), Playlists("Playlists")
}

enum class LibraryCategory(val label: String) {
    Songs("Songs"), Albums("Albums"), Artists("Artists"),
    Folders("Folders"), Genres("Genres"), Favorites("Favorites"), Downloads("Downloads")
}

enum class SortMode(val label: String) {
    Title("Title"), Artist("Artist"), Album("Album"),
    Recent("Recently added"), Duration("Duration")
}

fun sortSongs(songs: List<Song>, mode: SortMode): List<Song> = when (mode) {
    SortMode.Title -> songs.sortedBy { it.title.lowercase() }
    SortMode.Artist -> songs.sortedWith(compareBy<Song> { it.artist.lowercase() }.thenBy { it.title.lowercase() })
    SortMode.Album -> songs.sortedWith(compareBy<Song> { it.album.lowercase() }.thenBy { it.track }.thenBy { it.title.lowercase() })
    SortMode.Recent -> songs.sortedByDescending { it.dateAdded }
    SortMode.Duration -> songs.sortedByDescending { it.durationMs }
}

/** Batch actions for multi-select. */
data class BatchActions(
    val onPlayNext: (List<Song>) -> Unit,
    val onAddToQueue: (List<Song>) -> Unit,
    val onAddToPlaylist: (List<Song>) -> Unit,
    val onFavorite: (List<Song>) -> Unit
)

// ---------------------------------------------------------------------------
// Song list with play/shuffle header and multi-select
// ---------------------------------------------------------------------------

@Composable
fun SongListContent(
    songs: List<Song>,
    favorites: Set<Long>,
    currentSongId: Long?,
    isPlaying: Boolean,
    actions: SongActions,
    batch: BatchActions,
    onSongClick: (List<Song>, Song) -> Unit,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    headerLabel: String? = null,
    emptyTitle: String = "Nothing here yet",
    emptyMessage: String = "Songs you add to your library will appear here.",
    bottomPadding: androidx.compose.ui.unit.Dp = 28.dp,
    reorder: ((Int, Int) -> Unit)? = null
) {
    val tokens = LocalIce.current
    var selectedIds by remember(songs) { mutableStateOf<Set<Long>>(emptySet()) }
    val selectionMode = selectedIds.isNotEmpty()
    val selectedSongs = songs.filter { it.id in selectedIds }

    Column(modifier.fillMaxSize()) {
        if (selectionMode) {
            GlassSurface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                shape = RoundedCornerShape(tokens.radius(20.dp)),
                strong = true
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${selectedIds.size} selected",
                            style = IceType.songTitle, color = tokens.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IceChip("Select all", false, { selectedIds = songs.map { it.id }.toSet() })
                        Spacer(Modifier.width(8.dp))
                        GlassIconButton(IceIcons.Close, "Clear selection", { selectedIds = emptySet() }, size = 38.dp, iconSize = 17.dp)
                    }
                    Spacer(Modifier.height(11.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { IceChip("Play next", false, { batch.onPlayNext(selectedSongs); selectedIds = emptySet() }, IceIcons.Next) }
                        item { IceChip("Add to queue", false, { batch.onAddToQueue(selectedSongs); selectedIds = emptySet() }, IceIcons.Queue) }
                        item { IceChip("Add to playlist", false, { batch.onAddToPlaylist(selectedSongs); selectedIds = emptySet() }, IceIcons.Playlists) }
                        item { IceChip("Favorite", false, { batch.onFavorite(selectedSongs); selectedIds = emptySet() }, IceIcons.Heart) }
                    }
                }
            }
        } else if (showHeader && songs.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                IceButton("Play", onClick = { onSongClick(songs, songs.first()) }, icon = IceIcons.Play)
                IceButton(
                    "Shuffle",
                    onClick = { onSongClick(songs.shuffled(), songs.random()) },
                    icon = IceIcons.Shuffle, primary = false
                )
                Spacer(Modifier.weight(1f))
                Text(
                    headerLabel ?: "${songs.size} songs",
                    style = IceType.caption, color = tokens.textTertiary
                )
            }
        }
        if (songs.isEmpty()) {
            EmptyState(IceIcons.Note, emptyTitle, emptyMessage)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 2.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                itemsIndexed(songs, key = { _, it -> it.id }) { index, song ->
                    SongRow(
                        song = song,
                        isCurrent = song.id == currentSongId,
                        isPlaying = isPlaying,
                        isFavorite = song.id in favorites,
                        actions = actions,
                        selectionMode = selectionMode,
                        selected = song.id in selectedIds,
                        onClick = {
                            if (selectionMode) {
                                selectedIds = if (song.id in selectedIds) selectedIds - song.id else selectedIds + song.id
                            } else {
                                onSongClick(songs, song)
                            }
                        },
                        onLongClick = {
                            selectedIds = if (song.id in selectedIds) selectedIds - song.id else selectedIds + song.id
                        },
                        trailing = if (reorder != null && !selectionMode) {
                            {
                                Row {
                                    GlassIconButton(
                                        IceIcons.ArrowUp, "Move up", { reorder(index, index - 1) },
                                        size = 36.dp, iconSize = 16.dp, glass = false,
                                        tint = if (index > 0) tokens.textSecondary else tokens.textTertiary.copy(alpha = 0.4f)
                                    )
                                    GlassIconButton(
                                        IceIcons.ArrowDown, "Move down", { reorder(index, index + 1) },
                                        size = 36.dp, iconSize = 16.dp, glass = false,
                                        tint = if (index < songs.lastIndex) tokens.textSecondary else tokens.textTertiary.copy(alpha = 0.4f)
                                    )
                                }
                            }
                        } else null
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

@Composable
fun HomeScreen(
    songs: List<Song>,
    favorites: Set<Long>,
    playlists: List<PlaylistEntity>,
    playlistSongs: List<PlaylistSongEntity>,
    historyIds: List<Long>,
    playCounts: Map<Long, Int>,
    currentSongId: Long?,
    isPlaying: Boolean,
    actions: SongActions,
    onPlayList: (List<Song>, Int, Boolean) -> Unit,
    onSongClick: (List<Song>, Song) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onSeeLibrary: (LibraryCategory) -> Unit,
    onSeePlaylists: () -> Unit,
    onOpenWrapped: () -> Unit = {},
    onOpenSoundSearch: () -> Unit = {}
) {
    val tokens = LocalIce.current
    val byId = remember(songs) { songs.associateBy { it.id } }
    val recentlyPlayed = historyIds.mapNotNull { byId[it] }
    val favoriteSongs = songs.filter { it.id in favorites }
    val recentlyAddedAll = songs.sortedByDescending { it.dateAdded }
    val recentlyAdded = recentlyAddedAll.take(14)
    val mostPlayedAll = playCounts.entries.sortedByDescending { it.value }
        .mapNotNull { byId[it.key] }
    val mostPlayed = mostPlayedAll.take(14)
    val albums = remember(songs) {
        songs.groupBy { it.album }.entries
            .sortedByDescending { entry -> entry.value.maxOf { it.dateAdded } }
            .take(14)
    }
    val artists = remember(songs) {
        songs.groupBy { it.artist }.entries
            .sortedByDescending { it.value.size }.take(14)
    }
    val suggested = remember(songs, favorites, playCounts) {
        val pool = (favoriteSongs + mostPlayed + songs.shuffled().take(20)).distinctBy { it.id }
        pool.shuffled()
    }
    val greeting = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Good night"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding()
                    .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IceWordmark(Modifier.weight(1f))
                GlassIconButton(IceIcons.Search, "Search", onSearch)
                Spacer(Modifier.width(10.dp))
                GlassIconButton(IceIcons.Settings, "Settings", onSettings)
            }
            Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text(greeting, style = IceType.display, color = tokens.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${songs.size} songs · ${songs.map { it.album }.distinct().size} albums · completely offline",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
        }
        item {
            // Quick shuffle hero
            GlassSurface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                shape = RoundedCornerShape(tokens.radius(28.dp)),
                strong = true
            ) {
                Box {
                    Box(
                        Modifier.matchParentSize().background(
                            Brush.linearGradient(
                                listOf(
                                    tokens.accent.copy(alpha = if (tokens.isDark) 0.20f else 0.14f),
                                    Color.Transparent
                                )
                            )
                        )
                    )
                    Row(
                        Modifier.padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Quick shuffle", style = IceType.sectionTitle, color = tokens.textPrimary)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Your whole library, beautifully mixed.",
                                style = IceType.metadata, color = tokens.textSecondary
                            )
                            Spacer(Modifier.height(14.dp))
                            IceButton("Shuffle all", onClick = {
                                if (songs.isNotEmpty()) {
                                    onPlayList(songs, songs.indices.random(), true)
                                }
                            }, icon = IceIcons.Shuffle)
                        }
                        val heroSong = recentlyPlayed.firstOrNull() ?: songs.firstOrNull()
                        if (heroSong != null) {
                            Artwork(heroSong, 96.dp, corner = 20.dp)
                        }
                    }
                }
            }
        }
        item {
            // ICE Wrapped entry point (real recorded listening only)
            GlassSurface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                shape = RoundedCornerShape(tokens.radius(28.dp)),
                strong = true
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Button) { onOpenWrapped() }
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape)
                            .background(
                                if (tokens.monochrome) tokens.accent
                                else Color(SPOTIFY_GREEN_ARGB)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            IceIcons.Sparkle, contentDescription = null,
                            tint = if (tokens.monochrome) tokens.onAccent else Color.Black,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("ICE Wrapped", style = IceType.sectionTitle, color = tokens.textPrimary)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "Your listening recap, from real plays recorded on this device",
                            style = IceType.metadata, color = tokens.textSecondary
                        )
                    }
                    Icon(
                        IceIcons.ChevronRight, contentDescription = null,
                        tint = tokens.textSecondary
                    )
                }
            }
        }
        item {
            // ICE Sound Search entry point
            GlassSurface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                shape = RoundedCornerShape(tokens.radius(28.dp)),
                strong = true
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Button) { onOpenSoundSearch() }
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(tokens.accentBrush),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(IceIcons.Mic, contentDescription = null, tint = tokens.onAccent, modifier = Modifier.size(24.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("ICE Sound Search", style = IceType.sectionTitle, color = tokens.textPrimary)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "Identify nearby music, or hum a melody to find the song",
                            style = IceType.metadata, color = tokens.textSecondary
                        )
                    }
                    Icon(IceIcons.ChevronRight, contentDescription = null, tint = tokens.textSecondary)
                }
            }
        }
        if (recentlyPlayed.isNotEmpty()) {
            item {
                HomeSongSection(
                    title = "Continue listening",
                    songs = recentlyPlayed.take(14),
                    currentSongId = currentSongId, isPlaying = isPlaying,
                    onSongClick = { song -> onSongClick(recentlyPlayed, song) }
                )
            }
        }
        if (favoriteSongs.isNotEmpty()) {
            item {
                HomeSongSection(
                    title = "Your favorites",
                    songs = favoriteSongs.take(14),
                    currentSongId = currentSongId, isPlaying = isPlaying,
                    onSeeAll = { onSeeLibrary(LibraryCategory.Favorites) },
                    onSongClick = { song -> onSongClick(favoriteSongs, song) }
                )
            }
        }
        if (mostPlayed.size >= 3) {
            item {
                HomeSongSection(
                    title = "Most played",
                    songs = mostPlayed,
                    currentSongId = currentSongId, isPlaying = isPlaying,
                    onSongClick = { song -> onSongClick(mostPlayedAll, song) }
                )
            }
        }
        if (recentlyAdded.isNotEmpty()) {
            item {
                HomeSongSection(
                    title = "Recently added",
                    songs = recentlyAdded,
                    currentSongId = currentSongId, isPlaying = isPlaying,
                    onSeeAll = { onSeeLibrary(LibraryCategory.Songs) },
                    onSongClick = { song -> onSongClick(recentlyAddedAll, song) }
                )
            }
        }
        if (albums.isNotEmpty()) {
            item {
                Column(Modifier.padding(top = 22.dp)) {
                    SectionHeader(
                        "Your albums",
                        Modifier.padding(horizontal = 20.dp),
                        actionLabel = "See all",
                        onAction = { onSeeLibrary(LibraryCategory.Albums) }
                    )
                    Spacer(Modifier.height(13.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(albums, key = { it.key }) { (album, albumSongs) ->
                            MediaCard(
                                song = albumSongs.first(),
                                title = album,
                                subtitle = albumSongs.first().artist,
                                onClick = { onOpenAlbum(album) }
                            )
                        }
                    }
                }
            }
        }
        if (artists.isNotEmpty()) {
            item {
                Column(Modifier.padding(top = 24.dp)) {
                    SectionHeader(
                        "Your artists",
                        Modifier.padding(horizontal = 20.dp),
                        actionLabel = "See all",
                        onAction = { onSeeLibrary(LibraryCategory.Artists) }
                    )
                    Spacer(Modifier.height(13.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(artists, key = { it.key }) { (artist, artistSongs) ->
                            Column(
                                Modifier.width(104.dp).clickable(role = Role.Button) { onOpenArtist(artist) },
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    Modifier.size(96.dp).clip(CircleShape)
                                        .border(
                                            1.dp,
                                            Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.glassBorderBottom)),
                                            CircleShape
                                        )
                                ) {
                                    Artwork(artistSongs.first(), 96.dp, corner = 999.dp, showBorder = false)
                                }
                                Spacer(Modifier.height(9.dp))
                                Text(
                                    artist, style = IceType.songTitle.copy(fontSize = 13.5.sp),
                                    color = tokens.textPrimary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center
                                )
                                Text(
                                    "${artistSongs.size} songs",
                                    style = IceType.caption, color = tokens.textTertiary
                                )
                            }
                        }
                    }
                }
            }
        }
        if (playlists.isNotEmpty()) {
            item {
                Column(Modifier.padding(top = 24.dp)) {
                    SectionHeader(
                        "Your playlists",
                        Modifier.padding(horizontal = 20.dp),
                        actionLabel = "See all",
                        onAction = onSeePlaylists
                    )
                    Spacer(Modifier.height(13.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(playlists, key = { it.id }) { playlist ->
                            val ids = playlistSongs.filter { it.playlistId == playlist.id }
                                .sortedBy { it.position }.map { it.songId }
                            val songsIn = ids.mapNotNull { byId[it] }
                            Column(Modifier.width(132.dp).clickable(role = Role.Button) { onOpenPlaylist(playlist.id) }) {
                                PlaylistArtwork(songsIn, 132.dp)
                                Spacer(Modifier.height(9.dp))
                                Text(
                                    playlist.name, style = IceType.songTitle.copy(fontSize = 13.5.sp),
                                    color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text("${songsIn.size} songs", style = IceType.caption, color = tokens.textTertiary)
                            }
                        }
                    }
                }
            }
        }
        if (suggested.size >= 4) {
            item {
                HomeSongSection(
                    title = "Suggested listening",
                    songs = suggested.take(14),
                    currentSongId = currentSongId, isPlaying = isPlaying,
                    onSongClick = { song -> onSongClick(suggested, song) }
                )
            }
        }
    }
}

@Composable
private fun HomeSongSection(
    title: String,
    songs: List<Song>,
    currentSongId: Long?,
    isPlaying: Boolean,
    onSongClick: (Song) -> Unit,
    onSeeAll: (() -> Unit)? = null
) {
    Column(Modifier.padding(top = 22.dp)) {
        SectionHeader(
            title,
            Modifier.padding(horizontal = 20.dp),
            actionLabel = if (onSeeAll != null) "See all" else null,
            onAction = onSeeAll
        )
        Spacer(Modifier.height(13.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(songs, key = { it.id }) { song ->
                MediaCard(
                    song = song,
                    title = song.title,
                    subtitle = song.artist,
                    isCurrent = song.id == currentSongId,
                    isPlaying = isPlaying,
                    onClick = { onSongClick(song) }
                )
            }
        }
    }
}

@Composable
fun MediaCard(
    song: Song,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    size: androidx.compose.ui.unit.Dp = 132.dp
) {
    val tokens = LocalIce.current
    Column(Modifier.width(size).clickable(role = Role.Button) { onClick() }) {
        Box {
            Artwork(song, size, corner = 18.dp)
            if (isCurrent) {
                Box(
                    Modifier.size(size).clip(RoundedCornerShape(tokens.radius(18.dp)))
                        .background(Color.Black.copy(alpha = 0.32f)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape)
                            .background(tokens.accent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isPlaying) IceIcons.Pause else IceIcons.Play,
                            contentDescription = null, tint = tokens.onAccent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(
            title, style = IceType.songTitle.copy(fontSize = 13.5.sp),
            color = if (isCurrent) tokens.accent else tokens.textPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(
            subtitle, style = IceType.caption, color = tokens.textTertiary,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

// ---------------------------------------------------------------------------
// Library
// ---------------------------------------------------------------------------

@Composable
fun LibraryScreen(
    songs: List<Song>,
    favorites: Set<Long>,
    category: LibraryCategory,
    onCategory: (LibraryCategory) -> Unit,
    sortMode: SortMode,
    onSortMode: (SortMode) -> Unit,
    albumGrid: Boolean,
    onAlbumGrid: (Boolean) -> Unit,
    currentSongId: Long?,
    isPlaying: Boolean,
    actions: SongActions,
    batch: BatchActions,
    onSongClick: (List<Song>, Song) -> Unit,
    onOpenGroup: (LibraryCategory, String) -> Unit,
    onSettings: () -> Unit,
    onOpenArtistProfiles: () -> Unit = {}
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Library", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "${songs.size} songs · ${songs.map { it.artist }.distinct().size} artists",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            GlassIconButton(IceIcons.Settings, "Settings", onSettings)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(LibraryCategory.entries) { item ->
                IceChip(item.label, selected = category == item, onClick = { onCategory(item) })
            }
        }
        when (category) {
            LibraryCategory.Songs, LibraryCategory.Favorites, LibraryCategory.Downloads -> {
                val downloadTasks by DownloadStore.tasks.collectAsState()
                LaunchedEffect(Unit) { DownloadStore.init(context) }
                val list = when (category) {
                    LibraryCategory.Favorites ->
                        sortSongs(songs.filter { it.id in favorites }, sortMode)
                    LibraryCategory.Downloads -> {
                        val completed = downloadTasks.filter {
                            it.status == DownloadStatus.Completed
                        }
                        sortSongs(songs.filter { song ->
                            completed.any { task ->
                                (task.title.equals(song.title, true) &&
                                    task.artist.equals(song.artist, true)) ||
                                    (song.path != null && task.fileName.isNotBlank() &&
                                        song.path.endsWith(task.fileName))
                            }
                        }, sortMode)
                    }
                    else -> sortSongs(songs, sortMode)
                }
                // One compact sort selector (v2.10) instead of a chip row
                // that wrapped/scrolled. SortMode has no asc/desc variant
                // (each mode's direction is fixed in sortSongs), so the
                // menu lists the modes exactly as persisted via onSortMode.
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    var sortMenuOpen by remember { mutableStateOf(false) }
                    Box {
                        Row(
                            Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(tokens.radius(999.dp)))
                                .background(
                                    Brush.verticalGradient(
                                        listOf(tokens.glassFill, tokens.glassFill)
                                    )
                                )
                                .border(
                                    1.dp,
                                    Brush.verticalGradient(
                                        listOf(tokens.glassBorderTop, tokens.glassBorderBottom)
                                    ),
                                    RoundedCornerShape(tokens.radius(999.dp))
                                )
                                .clickable(role = Role.Button) { sortMenuOpen = true }
                                .semantics {
                                    contentDescription =
                                        "Sort by ${sortMode.label}. Change sort order"
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                IceIcons.Sort, contentDescription = null,
                                tint = tokens.textTertiary, modifier = Modifier.size(17.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Sort by: ",
                                style = IceType.label, color = tokens.textSecondary,
                                maxLines = 1
                            )
                            Text(
                                sortMode.label,
                                style = IceType.label, color = tokens.textPrimary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                IceIcons.ChevronDown, contentDescription = null,
                                tint = tokens.textTertiary, modifier = Modifier.size(16.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = sortMenuOpen,
                            onDismissRequest = { sortMenuOpen = false },
                            shadowElevation = 0.dp,
                            modifier = Modifier
                                .background(tokens.surface, RoundedCornerShape(tokens.radius(20.dp)))
                                .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(20.dp)))
                        ) {
                            SortMode.entries.forEach { mode ->
                                val selected = sortMode == mode
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            mode.label,
                                            style = IceType.bodyMedium,
                                            color = if (selected) tokens.accent else tokens.textPrimary
                                        )
                                    },
                                    leadingIcon = {
                                        if (selected) {
                                            Icon(
                                                IceIcons.Check, contentDescription = "Selected",
                                                tint = tokens.accent, modifier = Modifier.size(19.dp)
                                            )
                                        } else {
                                            Spacer(Modifier.size(19.dp))
                                        }
                                    },
                                    onClick = {
                                        sortMenuOpen = false
                                        onSortMode(mode)
                                    }
                                )
                            }
                        }
                    }
                }
                SongListContent(
                    songs = list,
                    favorites = favorites,
                    currentSongId = currentSongId,
                    isPlaying = isPlaying,
                    actions = actions,
                    batch = batch,
                    onSongClick = onSongClick,
                    emptyTitle = when (category) { LibraryCategory.Favorites -> "No favorites yet"; LibraryCategory.Downloads -> "No downloads yet"; else -> "No songs" },
                    emptyMessage = if (category == LibraryCategory.Favorites) {
                        "Tap the heart on any song and it will live here."
                    } else if (category == LibraryCategory.Downloads) {
                        "Download licensed tracks from Discover and they will live here for offline playback."
                    } else {
                        "Add audio files to this device, then rescan from Settings."
                    }
                )
            }
            LibraryCategory.Albums -> {
                val albums = remember(songs) {
                    songs.groupBy { it.album }.entries.sortedBy { it.key.lowercase() }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${albums.size} albums", style = IceType.caption, color = tokens.textTertiary, modifier = Modifier.weight(1f))
                    GlassIconButton(
                        IceIcons.Grid, "Grid view", { onAlbumGrid(true) },
                        size = 40.dp, iconSize = 19.dp, active = albumGrid
                    )
                    Spacer(Modifier.width(8.dp))
                    GlassIconButton(
                        IceIcons.ListIcon, "List view", { onAlbumGrid(false) },
                        size = 40.dp, iconSize = 19.dp, active = !albumGrid
                    )
                }
                if (albums.isEmpty()) {
                    EmptyState(IceIcons.Album, "No albums", "Albums from your library will appear here.")
                } else if (albumGrid) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 150.dp),
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 28.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        gridItems(albums, key = { it.key }) { (album, albumSongs) ->
                            Column(Modifier.clickable(role = Role.Button) { onOpenGroup(LibraryCategory.Albums, album) }) {
                                Artwork(
                                    albumSongs.first(), 0.dp,
                                    modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                    corner = 18.dp
                                )
                                Spacer(Modifier.height(9.dp))
                                Text(album, style = IceType.songTitle.copy(fontSize = 14.sp), color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val year = albumSongs.maxOf { it.year }
                                Text(
                                    albumSongs.first().artist +
                                        if (year > 0) " · $year" else "",
                                    style = IceType.caption, color = tokens.textTertiary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text("${albumSongs.size} tracks", style = IceType.caption, color = tokens.textTertiary)
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 28.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(albums, key = { it.key }) { (album, albumSongs) ->
                            GroupRow(
                                song = albumSongs.first(),
                                title = album,
                                subtitle = "${albumSongs.first().artist} · ${albumSongs.size} tracks",
                                onClick = { onOpenGroup(LibraryCategory.Albums, album) }
                            )
                        }
                    }
                }
            }
            LibraryCategory.Artists, LibraryCategory.Folders, LibraryCategory.Genres -> {
                val groups = remember(songs, category) {
                    val grouped = when (category) {
                        LibraryCategory.Artists -> songs.groupBy { it.artist }
                        LibraryCategory.Folders -> songs.groupBy { it.folder }
                        else -> songs.groupBy { it.genre }
                    }
                    grouped.entries.sortedBy { it.key.lowercase() }
                }
                if (groups.isEmpty()) {
                    EmptyState(IceIcons.Library, "Nothing here yet", "Your library groups will appear here.")
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 28.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (category == LibraryCategory.Artists) {
                            item(key = "artist-profiles-entry") {
                                ArtistProfilesEntry(onOpenArtistProfiles)
                            }
                        }
                        items(groups, key = { it.key }) { (name, groupSongs) ->
                            GroupRow(
                                song = groupSongs.first(),
                                title = name,
                                subtitle = when (category) {
                                    LibraryCategory.Artists ->
                                        "${groupSongs.size} songs · ${groupSongs.map { it.album }.distinct().size} albums"
                                    else -> "${groupSongs.size} songs"
                                },
                                round = category == LibraryCategory.Artists,
                                onClick = { onOpenGroup(category, name) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GroupRow(
    song: Song?,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    round: Boolean = false
) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radius(18.dp)))
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (round) {
            Box(Modifier.size(54.dp).clip(CircleShape)) {
                Artwork(song, 54.dp, corner = 999.dp, showBorder = false)
            }
        } else {
            Artwork(song, 54.dp, corner = 13.dp)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = IceType.songTitle, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = IceType.metadata, color = tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(IceIcons.ChevronRight, contentDescription = null, tint = tokens.textTertiary, modifier = Modifier.size(20.dp))
    }
}

/** Detail header for album / artist / folder / genre / playlist. */
@Composable
fun CollectionHeader(
    title: String,
    subtitle: String,
    artwork: @Composable () -> Unit,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val tokens = LocalIce.current
    Column(
        Modifier.fillMaxWidth().statusBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
            Spacer(Modifier.weight(1f))
            trailing?.invoke()
        }
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            artwork()
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title, style = IceType.screenTitle.copy(fontSize = 22.sp),
                    color = tokens.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = IceType.metadata, color = tokens.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Blend [seed] toward [base] by [strength], then keep pulling toward
 *  [base] until the result is safely on the theme's side of mid-luminance,
 *  so theme text stays contrast-safe over a playlist gradient stop. */
private fun playlistGradientStop(base: Color, seed: Color, isDark: Boolean, strength: Float): Color {
    fun blend(a: Color, b: Color, t: Float) = Color(
        red = a.red + (b.red - a.red) * t,
        green = a.green + (b.green - a.green) * t,
        blue = a.blue + (b.blue - a.blue) * t
    )
    var stop = blend(base, seed, strength)
    var guard = 0
    while (guard < 8 &&
        ((isDark && stop.luminanceSafe() > 0.30f) || (!isDark && stop.luminanceSafe() < 0.72f))
    ) {
        stop = blend(stop, base, 0.35f)
        guard++
    }
    return stop
}

/**
 * Dynamic playlist detail header (v2.10): gradient sampled from the hero
 * track's artwork — the currently playing track when it is in this
 * playlist, otherwise the first track known to resolve artwork,
 * otherwise the first track. Artwork itself renders through [Artwork],
 * so the manual > retrieved > global > transparent priority applies
 * unchanged, and the gradient crossfades when the hero track changes.
 * [description] is shown only when a playlist actually has one
 * (PlaylistEntity currently has no description field).
 */
@Composable
fun PlaylistHeader(
    title: String,
    songs: List<Song>,
    currentSongId: Long?,
    description: String? = null,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val artworkVersion by ArtworkEngine.version.collectAsState()

    // Re-pick the hero when playback moves or artwork resolution changes
    // (manual cover set, discovery landed, global default changed).
    val hero = remember(songs, currentSongId, artworkVersion) {
        // Only the first artwork-ready track matters, and only when the
        // current track is not in this playlist — avoid stat-ing cached
        // artwork files for the whole playlist on every track change.
        val currentInPlaylist = currentSongId != null && songs.any { it.id == currentSongId }
        val firstReadyId = if (currentInPlaylist) null else songs.firstOrNull {
            it.artworkUri != null || ArtworkEngine.hasCached(context, it)
        }?.id
        val index = playlistHeroIndex(
            songs.map { it.id }, currentSongId,
            firstReadyId?.let { setOf(it) } ?: emptySet()
        )
        songs.getOrNull(index)
    }
    val heroIsCurrent = hero != null && hero.id == currentSongId

    // Palette extraction is cached by song id + artwork version + bitmap
    // identity, so recomposition / returning to a previous hero track
    // never re-samples the same artwork.
    val heroBitmap = rememberArtwork(hero, 256)
    val paletteCache = remember { mutableMapOf<String, Pair<Color, Color>>() }
    var palette by remember { mutableStateOf<Pair<Color, Color>?>(null) }
    LaunchedEffect(hero?.id, artworkVersion, heroBitmap) {
        palette = if (hero == null || heroBitmap == null) {
            null
        } else {
            val key = "${hero.id}:$artworkVersion:${System.identityHashCode(heroBitmap)}"
            paletteCache[key] ?: kotlinx.coroutines.withContext(
                kotlinx.coroutines.Dispatchers.Default
            ) {
                ArtworkEngine.palette(heroBitmap)?.let { (dominant, complementary) ->
                    Color(dominant.toArgb()) to Color(complementary.toArgb())
                }
            }?.also { paletteCache[key] = it }
        }
    }

    val transitionMs = if (tokens.animationScale > 0f) {
        (520 * tokens.animationScale).toInt().coerceAtLeast(120)
    } else 1
    val dominantSeed = (palette?.first ?: tokens.glassTint)
        .let { if (tokens.monochrome) it.toGrayscale() else it }
    val complementarySeed = (palette?.second ?: tokens.accentSecondary)
        .let { if (tokens.monochrome) it.toGrayscale() else it }
    val topTarget = playlistGradientStop(
        tokens.background, dominantSeed, tokens.isDark,
        strength = if (tokens.isDark) 0.55f else 0.38f
    )
    val midTarget = playlistGradientStop(
        tokens.background, complementarySeed, tokens.isDark,
        strength = if (tokens.isDark) 0.34f else 0.24f
    )
    val gradientTop by animateColorAsState(topTarget, tween(transitionMs), label = "playlistGradientTop")
    val gradientMid by animateColorAsState(midTarget, tween(transitionMs), label = "playlistGradientMid")

    Box(
        Modifier.fillMaxWidth().background(
            Brush.verticalGradient(listOf(gradientTop, gradientMid, tokens.background))
        )
    ) {
        Column(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
                Spacer(Modifier.weight(1f))
                trailing?.invoke()
            }
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Prominent hero artwork; the glass shows through the
                // transparent fallback when no artwork resolves.
                GlassSurface(
                    shape = RoundedCornerShape(tokens.radius(20.dp)),
                    strong = true
                ) {
                    Artwork(hero, 132.dp, corner = 20.dp, showBorder = false)
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = IceType.screenTitle.copy(fontSize = 26.sp, lineHeight = 31.sp),
                        color = tokens.textPrimary, maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!description.isNullOrBlank()) {
                        Spacer(Modifier.height(5.dp))
                        Text(
                            description, style = IceType.body,
                            color = tokens.textSecondary, maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${songs.size} ${if (songs.size == 1) "track" else "tracks"}" +
                            if (songs.isNotEmpty()) {
                                " · ${formatDuration(songs.sumOf { it.durationMs })}"
                            } else "",
                        style = IceType.metadata, color = tokens.textSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    if (heroIsCurrent && hero != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Now playing · ${hero.title}",
                            style = IceType.caption.copy(fontWeight = FontWeight.Bold),
                            color = tokens.accent, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Search
// ---------------------------------------------------------------------------

@Composable
fun SearchScreen(
    songs: List<Song>,
    favorites: Set<Long>,
    recentSearches: List<String>,
    currentSongId: Long?,
    isPlaying: Boolean,
    actions: SongActions,
    batch: BatchActions,
    onSongClick: (List<Song>, Song) -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onCommitSearch: (String) -> Unit,
    onClearRecents: () -> Unit,
    onSettings: () -> Unit,
    onOpenSoundSearch: () -> Unit = {}
) {
    val tokens = LocalIce.current
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()
    val results = remember(songs, q) {
        if (q.isEmpty()) emptyList() else songs.filter {
            it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q) || it.folder.lowercase().contains(q) ||
                it.genre.lowercase().contains(q)
        }.sortedWith(
            compareByDescending<Song> { it.title.lowercase().startsWith(q) }
                .thenBy { it.title.lowercase() }
        )
    }
    val albumResults = remember(results, q) {
        if (q.isEmpty()) emptyList()
        else results.groupBy { it.album }.entries
            .filter { it.key.lowercase().contains(q) }.take(6)
    }
    val artistResults = remember(results, q) {
        if (q.isEmpty()) emptyList()
        else results.groupBy { it.artist }.entries
            .filter { it.key.lowercase().contains(q) }.take(6)
    }
    val suggestions = remember(songs, q) {
        if (q.isEmpty()) emptyList()
        else (songs.map { it.artist } + songs.map { it.album })
            .distinct().filter { it.lowercase().startsWith(q) && !it.equals(query.trim(), true) }
            .take(5)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Search", style = IceType.screenTitle, color = tokens.textPrimary, modifier = Modifier.weight(1f))
            GlassIconButton(IceIcons.Mic, "ICE Sound Search", onOpenSoundSearch)
            Spacer(Modifier.width(10.dp))
            GlassIconButton(IceIcons.Settings, "Settings", onSettings)
        }
        GlassSurface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            shape = RoundedCornerShape(tokens.radius(20.dp)),
            strong = true
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp).heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(IceIcons.Search, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(11.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text("Songs, artists, albums, folders", style = IceType.body, color = tokens.textTertiary)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = IceType.bodyMedium.copy(color = tokens.textPrimary),
                        cursorBrush = SolidColor(tokens.accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (query.isNotEmpty()) {
                    GlassIconButton(IceIcons.Close, "Clear search", { query = "" }, size = 38.dp, iconSize = 17.dp, glass = false, tint = tokens.textSecondary)
                }
            }
        }
        when {
            q.isEmpty() -> {
                LazyColumn(
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 28.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (recentSearches.isNotEmpty()) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Recent searches", style = IceType.sectionTitle, color = tokens.textPrimary, modifier = Modifier.weight(1f))
                                Text(
                                    "Clear", style = IceType.label, color = tokens.accent,
                                    modifier = Modifier.clip(RoundedCornerShape(999.dp))
                                        .clickable(role = Role.Button) { onClearRecents() }
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        items(recentSearches) { recent ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(tokens.radius(16.dp)))
                                    .clickable(role = Role.Button) { query = recent }
                                    .padding(horizontal = 8.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(IceIcons.History, contentDescription = null, tint = tokens.textTertiary, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(13.dp))
                                Text(recent, style = IceType.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(IceIcons.ArrowUp, contentDescription = null, tint = tokens.textTertiary, modifier = Modifier.size(17.dp).graphicsLayer { rotationZ = 45f })
                            }
                        }
                    } else {
                        item {
                            EmptyState(
                                IceIcons.Search, "Search your library",
                                "Everything is searched locally on this device — titles, artists, albums and folders."
                            )
                        }
                    }
                }
            }
            results.isEmpty() -> {
                EmptyState(
                    IceIcons.Search, "No results for \"${query.trim()}\"",
                    "Check the spelling, or try an artist, album or folder name.",
                    actionLabel = "Clear search",
                    onAction = { query = "" }
                )
            }
            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 28.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (suggestions.isNotEmpty()) {
                        item {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(suggestions) { suggestion ->
                                    IceChip(suggestion, false, { query = suggestion }, IceIcons.Search)
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                        }
                    }
                    if (artistResults.isNotEmpty()) {
                        item {
                            Text("Artists", style = IceType.sectionTitle, color = tokens.textPrimary, modifier = Modifier.padding(horizontal = 10.dp))
                            Spacer(Modifier.height(6.dp))
                        }
                        items(artistResults, key = { "artist-${it.key}" }) { (artist, artistSongs) ->
                            GroupRow(artistSongs.first(), artist, "${artistSongs.size} songs", round = true, onClick = {
                                onCommitSearch(query); onOpenArtist(artist)
                            })
                        }
                        item { Spacer(Modifier.height(14.dp)) }
                    }
                    if (albumResults.isNotEmpty()) {
                        item {
                            Text("Albums", style = IceType.sectionTitle, color = tokens.textPrimary, modifier = Modifier.padding(horizontal = 10.dp))
                            Spacer(Modifier.height(6.dp))
                        }
                        items(albumResults, key = { "album-${it.key}" }) { (album, albumSongs) ->
                            GroupRow(albumSongs.first(), album, "${albumSongs.first().artist} · ${albumSongs.size} tracks", onClick = {
                                onCommitSearch(query); onOpenAlbum(album)
                            })
                        }
                        item { Spacer(Modifier.height(14.dp)) }
                    }
                    item {
                        Text("Songs", style = IceType.sectionTitle, color = tokens.textPrimary, modifier = Modifier.padding(horizontal = 10.dp))
                        Spacer(Modifier.height(6.dp))
                    }
                    items(results.take(80), key = { it.id }) { song ->
                        SongRow(
                            song = song,
                            isCurrent = song.id == currentSongId,
                            isPlaying = isPlaying,
                            isFavorite = song.id in favorites,
                            actions = actions,
                            onClick = {
                                onCommitSearch(query)
                                onSongClick(results, song)
                            }
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Playlists
// ---------------------------------------------------------------------------

@Composable
fun PlaylistsScreen(
    playlists: List<PlaylistEntity>,
    playlistSongs: List<PlaylistSongEntity>,
    songs: List<Song>,
    onOpen: (Long) -> Unit,
    onCreate: () -> Unit,
    onRename: (PlaylistEntity) -> Unit,
    onDuplicate: (PlaylistEntity) -> Unit,
    onDelete: (PlaylistEntity) -> Unit,
    onSettings: () -> Unit,
    favorites: Set<Long> = emptySet(),
    playCounts: Map<Long, Int> = emptyMap(),
    onPlaySongs: (List<Song>, Boolean) -> Unit = { _, _ -> },
    onQueueSongs: (List<Song>) -> Unit = {},
    onLibraryChanged: () -> Unit = {},
    onStatus: (String) -> Unit = {}
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val byId = remember(songs) { songs.associateBy { it.id } }
    var exportPending by remember { mutableStateOf<Pair<String, String>?>(null) }
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val pending = exportPending
        exportPending = null
        if (uri != null && pending != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openOutputStream(uri, "wt")?.use {
                            it.write(pending.second.toByteArray(Charsets.UTF_8))
                        } != null
                    } catch (_: Exception) {
                        false
                    }
                }
                onStatus(
                    if (ok) "Exported \"${pending.first}\" as M3U8"
                    else "Export failed — nothing was written."
                )
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Playlists", style = IceType.screenTitle, color = tokens.textPrimary)
                Text("${playlists.size} playlists", style = IceType.metadata, color = tokens.textSecondary)
            }
            GlassIconButton(IceIcons.Settings, "Settings", onSettings)
        }
        if (playlists.isEmpty()) {
            LazyColumn(
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 28.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    PlaylistToolsSection(
                        songs = songs, favorites = favorites,
                        playCounts = playCounts, onPlaySongs = onPlaySongs,
                        onQueueSongs = onQueueSongs,
                        onLibraryChanged = onLibraryChanged, onStatus = onStatus
                    )
                }
                item {
                    EmptyState(
                        IceIcons.Playlists, "No playlists yet",
                        "Create a playlist for a mood, a drive, a workout — then add songs from any song menu.",
                        actionLabel = "Create playlist",
                        onAction = onCreate
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    PlaylistToolsSection(
                        songs = songs, favorites = favorites,
                        playCounts = playCounts, onPlaySongs = onPlaySongs,
                        onQueueSongs = onQueueSongs,
                        onLibraryChanged = onLibraryChanged, onStatus = onStatus
                    )
                }
                item {
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        shape = RoundedCornerShape(tokens.radius(22.dp)),
                        strong = true
                    ) {
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.Button) { onCreate() }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(52.dp).clip(CircleShape).background(tokens.accent),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(IceIcons.Plus, contentDescription = null, tint = tokens.onAccent, modifier = Modifier.size(24.dp))
                            }
                            Spacer(Modifier.width(14.dp))
                            Column {
                                Text("New playlist", style = IceType.songTitle, color = tokens.textPrimary)
                                Text("Start a new collection", style = IceType.metadata, color = tokens.textSecondary)
                            }
                        }
                    }
                }
                items(playlists, key = { it.id }) { playlist ->
                    val songsIn = playlistSongs.filter { it.playlistId == playlist.id }
                        .sortedBy { it.position }.mapNotNull { byId[it.songId] }
                    var menuOpen by remember(playlist.id) { mutableStateOf(false) }
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(tokens.radius(22.dp))
                    ) {
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(playlist.id) }
                                .padding(13.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PlaylistArtwork(songsIn, 58.dp)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(playlist.name, style = IceType.songTitle, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "${songsIn.size} songs" +
                                        if (songsIn.isNotEmpty()) " · ${formatDuration(songsIn.sumOf { it.durationMs })}" else "",
                                    style = IceType.metadata, color = tokens.textSecondary
                                )
                            }
                            Box {
                                GlassIconButton(
                                    IceIcons.MoreVert, "Playlist actions", { menuOpen = true },
                                    size = 42.dp, iconSize = 20.dp, glass = false, tint = tokens.textSecondary
                                )
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false },
                                    shadowElevation = 0.dp,
                                    modifier = Modifier.background(tokens.surface, RoundedCornerShape(tokens.radius(20.dp)))
                                        .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(20.dp)))
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Open", style = IceType.bodyMedium, color = tokens.textPrimary) },
                                        leadingIcon = { Icon(IceIcons.Playlists, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
                                        onClick = { menuOpen = false; onOpen(playlist.id) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rename", style = IceType.bodyMedium, color = tokens.textPrimary) },
                                        leadingIcon = { Icon(IceIcons.Edit, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
                                        onClick = { menuOpen = false; onRename(playlist) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Duplicate", style = IceType.bodyMedium, color = tokens.textPrimary) },
                                        leadingIcon = { Icon(IceIcons.Copy, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
                                        onClick = { menuOpen = false; onDuplicate(playlist) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Export M3U8", style = IceType.bodyMedium, color = tokens.textPrimary) },
                                        leadingIcon = { Icon(IceIcons.Share, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp)) },
                                        onClick = {
                                            menuOpen = false
                                            exportPending = playlist.name to PlaylistIO.writeM3u(
                                                playlist.name,
                                                songsIn.map {
                                                    PlaylistIO.ExportTrack(it.path, it.title, it.artist, it.durationMs)
                                                }
                                            )
                                            exportPicker.launch(
                                                playlist.name.replace(Regex("[^A-Za-z0-9 _-]"), "_") + ".m3u8"
                                            )
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete playlist", style = IceType.bodyMedium, color = tokens.danger) },
                                        leadingIcon = { Icon(IceIcons.Trash, contentDescription = null, tint = tokens.danger, modifier = Modifier.size(19.dp)) },
                                        onClick = { menuOpen = false; onDelete(playlist) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

data class AppearanceState(
    val themeId: IceThemeId,
    val accentOverride: Color?,
    val glassIntensity: Float,
    val cornerScale: Float,
    val dynamicColor: Boolean,
    val bwVariant: BlackWhiteVariant = BlackWhiteVariant.Balanced,
    val glass: GlassConfig = GlassConfig(),
    val npLayout: NowPlayingLayout = NowPlayingLayout.LiquidGlass,
    val npDynamicBackground: Boolean = true,
    val npAnimatedArtwork: Boolean = true,
    val npAmbientColor: Boolean = true,
    val npTransitions: Boolean = true,
    /** Null = theme default (Spotify solid, others gradient). */
    val colorMode: ColorRenderMode? = null,
    /** Custom palette applied via the Custom theme; "" = none. */
    val appliedPaletteId: String = ""
)

@Composable
fun SettingsScreen(
    appearance: AppearanceState,
    systemDark: Boolean,
    onTheme: (IceThemeId) -> Unit,
    onAccent: (Color?) -> Unit,
    onGlass: (Float) -> Unit,
    onCorner: (Float) -> Unit,
    onDynamicColor: (Boolean) -> Unit,
    crossfadeSeconds: Int,
    onCrossfade: (Int) -> Unit,
    sortMode: SortMode,
    onSortMode: (SortMode) -> Unit,
    albumGrid: Boolean,
    onAlbumGrid: (Boolean) -> Unit,
    songCount: Int,
    albumCount: Int,
    artistCount: Int,
    onBack: () -> Unit,
    onRescan: () -> Unit,
    onEqualizer: () -> Unit,
    onSleepTimer: () -> Unit,
    onAppearance: (AppearanceState) -> Unit = {},
    songs: List<Song> = emptyList(),
    onOpenWrapped: () -> Unit = {},
    onOpenSoundSearch: () -> Unit = {},
    onOpenPreservation: () -> Unit = {},
    onOpenLibraryHealth: () -> Unit = {},
    onOpenLibraryFilters: () -> Unit = {},
    onOpenDuplicates: () -> Unit = {},
    onOpenArtistIntelligence: () -> Unit = {},
    onStatus: (String) -> Unit = {}
) {
    val tokens = LocalIce.current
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
            Text("Settings", style = IceType.screenTitle, color = tokens.textPrimary)
        }

        SettingsSection("Appearance") {
            Text("Theme", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(4.dp))
            Text("Applies instantly across the whole app.", style = IceType.metadata, color = tokens.textSecondary)
            Spacer(Modifier.height(14.dp))
            IceThemeId.entries.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                    row.forEach { theme ->
                        ThemePreviewCard(
                            theme = theme,
                            systemDark = systemDark,
                            bwVariant = appearance.bwVariant,
                            selected = appearance.themeId == theme,
                            onClick = { onTheme(theme) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(11.dp))
            }
            if (appearance.themeId == IceThemeId.BlackWhite) {
                Spacer(Modifier.height(8.dp))
                Text("BLACK & WHITE variation", style = IceType.bodyMedium, color = tokens.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Strictly grayscale interface. Album artwork keeps its colors.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BlackWhiteVariant.entries.forEach { variant ->
                        IceChip(variant.label, selected = appearance.bwVariant == variant, onClick = {
                            onAppearance(appearance.copy(bwVariant = variant))
                        })
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            Spacer(Modifier.height(6.dp))
            if (appearance.themeId != IceThemeId.BlackWhite) {
                Text("Accent color", style = IceType.bodyMedium, color = tokens.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text("Overrides the theme accent. Choose Default to return to the theme.", style = IceType.metadata, color = tokens.textSecondary)
                Spacer(Modifier.height(12.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                    item {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.size(46.dp).clip(CircleShape)
                                    .background(tokens.surfaceVariant)
                                    .border(
                                        if (appearance.accentOverride == null) 2.dp else 1.dp,
                                        if (appearance.accentOverride == null) tokens.accent else tokens.hairline,
                                        CircleShape
                                    )
                                    .clickable(role = Role.Button) { onAccent(null) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (appearance.accentOverride == null) {
                                    Icon(IceIcons.Check, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(19.dp))
                                } else {
                                    Icon(IceIcons.Crystal, contentDescription = null, tint = tokens.textSecondary, modifier = Modifier.size(19.dp))
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            Text("Default", style = IceType.caption, color = tokens.textSecondary)
                        }
                    }
                    items(AccentSwatches) { (name, color) ->
                        val selected = appearance.accentOverride == color
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.size(46.dp).clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.75f))))
                                    .border(
                                        if (selected) 2.5.dp else 1.dp,
                                        if (selected) tokens.textPrimary else Color.White.copy(alpha = 0.35f),
                                        CircleShape
                                    )
                                    .clickable(role = Role.Button) { onAccent(color) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Icon(
                                        IceIcons.Check, contentDescription = null,
                                        tint = if (color.luminanceSafe() > 0.45f) Color(0xFF0B141C) else Color.White,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(name, style = IceType.caption, color = tokens.textSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            LabeledSlider(
                label = "Glass intensity",
                valueText = "${(appearance.glassIntensity * 100).roundToInt()}%",
                fraction = appearance.glassIntensity,
                onChange = onGlass
            )
            LabeledSlider(
                label = "Corner roundness",
                valueText = when {
                    appearance.cornerScale < 0.75f -> "Sharp"
                    appearance.cornerScale > 1.25f -> "Soft"
                    else -> "Balanced"
                },
                fraction = (appearance.cornerScale - 0.4f) / 1.2f,
                onChange = { onCorner(0.4f + it * 1.2f) }
            )
            SettingsToggleRow(
                title = "Artwork colors",
                subtitle = "Ambient backgrounds derived from album artwork",
                checked = appearance.dynamicColor,
                onChecked = onDynamicColor
            )
            SettingsToggleRow(
                title = "Album grid",
                subtitle = "Show albums as a grid instead of a list",
                checked = albumGrid,
                onChecked = onAlbumGrid
            )
        }

        SettingsSection("Appearance — Color Studio") {
            ColorStudioSection(appearance = appearance, onAppearance = onAppearance)
        }

        SettingsSection("Controls — Slider Studio") {
            SliderStudioSection()
        }

        SettingsSection("Glass & Motion") {
            val glass = appearance.glass
            fun update(updated: GlassConfig) = onAppearance(appearance.copy(glass = updated))
            Text(
                "The original ICE glass: translucent fill and reflective top edge, with no drop shadows. " +
                    "These controls tune the artwork backdrop and ambient motion around it.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(8.dp))
            LabeledSlider(
                label = "Background blur",
                valueText = "${(glass.blurIntensity * 100).roundToInt()}%",
                fraction = glass.blurIntensity,
                onChange = { update(glass.copy(blurIntensity = it)) }
            )
            LabeledSlider(
                label = "Animation intensity",
                valueText = "${(glass.animationIntensity * 100).roundToInt()}%",
                fraction = glass.animationIntensity,
                onChange = { update(glass.copy(animationIntensity = it)) }
            )
            Spacer(Modifier.height(6.dp))
            Text("Performance mode", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassPerformance.entries.forEach { mode ->
                    IceChip(mode.label, selected = glass.performance == mode, onClick = {
                        update(glass.copy(performance = mode))
                    })
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Battery saving reduces backdrop blur and stops ambient animation.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            SettingsToggleRow(
                "Reduce animations",
                "Still artwork and background transitions",
                glass.reduceAnimations
            ) { update(glass.copy(reduceAnimations = it)) }
        }

        SettingsSection("Downloads") {
            val context = androidx.compose.ui.platform.LocalContext.current
            var wifiOnly by remember { mutableStateOf(IcePrefs.downloadWifiOnly(context)) }
            var limit by remember { mutableIntStateOf(IcePrefs.downloadLimit(context)) }
            var location by remember { mutableStateOf(IcePrefs.downloadLocation(context)) }
            var autoAdd by remember { mutableStateOf(IcePrefs.downloadAutoAdd(context)) }
            var notifications by remember { mutableStateOf(IcePrefs.downloadNotifications(context)) }
            var historyStatus by remember { mutableStateOf<String?>(null) }
            Text(
                "Discover downloads only Creative Commons / public-domain tracks from " +
                    "Internet Archive and ccMixter, with the license shown on every track.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            SettingsToggleRow(
                "Wi-Fi-only downloads",
                "Wait for Wi-Fi before downloading",
                wifiOnly
            ) { wifiOnly = it; IcePrefs.setDownloadWifiOnly(context, it) }
            Spacer(Modifier.height(8.dp))
            Text("Simultaneous downloads", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (1..4).forEach { value ->
                    IceChip(value.toString(), selected = limit == value, onClick = {
                        limit = value
                        IcePrefs.setDownloadLimit(context, value)
                        DownloadManager.schedule(context)
                    })
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Download location", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceChip("Music/ICE", selected = location == "public", onClick = {
                    location = "public"; IcePrefs.setDownloadLocation(context, "public")
                })
                IceChip("ICE app folder", selected = location == "app", onClick = {
                    location = "app"; IcePrefs.setDownloadLocation(context, "app")
                })
            }
            SettingsToggleRow(
                "Add to library automatically",
                "Scan downloads into your ICE library for offline playback",
                autoAdd
            ) { autoAdd = it; IcePrefs.setDownloadAutoAdd(context, it) }
            SettingsToggleRow(
                "Download notifications",
                "Progress and completion notifications",
                notifications
            ) { notifications = it; IcePrefs.setDownloadNotifications(context, it) }
            Spacer(Modifier.height(8.dp))
            IceButton(
                "Clear completed download history",
                onClick = {
                    DownloadStore.init(context)
                    DownloadManager.clearHistory(context)
                    historyStatus = "Completed history cleared"
                },
                primary = false,
                modifier = Modifier.fillMaxWidth()
            )
            if (historyStatus != null) {
                Spacer(Modifier.height(8.dp))
                Text(historyStatus ?: "", style = IceType.caption, color = tokens.accent)
            }
            Spacer(Modifier.height(18.dp))
            Text("YouTube Data API key (optional)", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(4.dp))
            Text(
                "Importer metadata works without a key via YouTube oEmbed. " +
                    "Your own YouTube Data API v3 key adds video duration and " +
                    "playlist items. It is stored only on this device.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            var ytKey by remember { mutableStateOf(IcePrefs.youtubeApiKey(context)) }
            var ytKeyStatus by remember { mutableStateOf<String?>(null) }
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(tokens.radius(16.dp)),
                strong = true
            ) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                    if (ytKey.isEmpty()) {
                        Text(
                            "Paste API key",
                            style = IceType.body, color = tokens.textTertiary
                        )
                    }
                    androidx.compose.foundation.text.BasicTextField(
                        value = ytKey,
                        onValueChange = { ytKey = it },
                        singleLine = true,
                        textStyle = IceType.body.copy(color = tokens.textPrimary),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(tokens.accent),
                        visualTransformation =
                            androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceButton("Save key", onClick = {
                    IcePrefs.setYoutubeApiKey(context, ytKey)
                    ytKeyStatus = if (ytKey.isBlank()) "Key cleared" else "Key saved"
                }, modifier = Modifier.weight(1f))
                IceButton("Clear", primary = false, onClick = {
                    ytKey = ""
                    IcePrefs.setYoutubeApiKey(context, "")
                    ytKeyStatus = "Key cleared"
                })
            }
            if (ytKeyStatus != null) {
                Spacer(Modifier.height(6.dp))
                Text(ytKeyStatus ?: "", style = IceType.caption, color = tokens.accent)
            }
        }

        SettingsSection("Personalization — Artwork") {
            GlobalArtworkSettings()
        }

        SettingsSection("Album Artwork") {
            val context = androidx.compose.ui.platform.LocalContext.current
            val scope = rememberCoroutineScope()
            var discovery by remember { mutableStateOf(IcePrefs.artworkDiscovery(context)) }
            var autoDownload by remember { mutableStateOf(IcePrefs.artworkAutoDownload(context)) }
            var wifiOnly by remember { mutableStateOf(IcePrefs.artworkWifiOnly(context)) }
            var quality by remember { mutableStateOf(IcePrefs.artworkQuality(context)) }
            var cacheLabel by remember { mutableStateOf("Counting cached artwork…") }
            var artworkStatus by remember { mutableStateOf<String?>(null) }
            fun refreshStats() {
                scope.launch {
                    val (count, bytes) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        ArtworkEngine.cacheStats(context)
                    }
                    cacheLabel = "$count downloaded ${if (count == 1) "cover" else "covers"} · ${formatBytes(bytes)}"
                }
            }
            LaunchedEffect(Unit) { refreshStats() }

            Text(
                "ICE uses embedded and local artwork first. When a cover is missing, it searches the iTunes Search API, then MusicBrainz with Cover Art Archive, accepting only confident artist and album matches. Only title, artist and album are sent. Downloaded covers are cached per album for offline use; uncertain matches are never shown as real artwork.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(8.dp))
            SettingsToggleRow(
                "Automatic artwork discovery",
                "Search online when a song has no local cover",
                discovery
            ) { discovery = it; IcePrefs.setArtworkDiscovery(context, it) }
            SettingsToggleRow(
                "Automatically download artwork",
                "Cache discovered covers. Off: only fetch on manual refresh.",
                autoDownload
            ) { autoDownload = it; IcePrefs.setArtworkAutoDownload(context, it) }
            SettingsToggleRow(
                "Download on Wi-Fi only",
                "Avoid mobile data for artwork downloads",
                wifiOnly
            ) { wifiOnly = it; IcePrefs.setArtworkWifiOnly(context, it) }
            Spacer(Modifier.height(6.dp))
            Text("Artwork quality", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceChip("Data saver", quality == "saver", {
                    quality = "saver"; IcePrefs.setArtworkQuality(context, "saver")
                })
                IceChip("Standard", quality == "standard", {
                    quality = "standard"; IcePrefs.setArtworkQuality(context, "standard")
                })
                IceChip("High", quality == "high", {
                    quality = "high"; IcePrefs.setArtworkQuality(context, "high")
                })
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Per-song artwork refresh and manual cover selection are in each song's menu. Songs without artwork show empty transparent artwork unless a global default image is set above.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            SettingsNavRow(
                IceIcons.Sparkle, "Refresh missing artwork",
                "Search for covers for albums without artwork",
                {
                    val queued = ArtworkEngine.refreshMissing(context, songs)
                    artworkStatus = if (queued == 0) {
                        "Nothing to refresh — every album already has artwork."
                    } else {
                        "Searching for $queued ${if (queued == 1) "album" else "albums"} in the background…"
                    }
                    refreshStats()
                }
            )
            SettingsNavRow(
                IceIcons.Trash, "Clear artwork cache",
                "$cacheLabel · manual covers are kept",
                {
                    scope.launch {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            ArtworkEngine.clearCache(context)
                        }
                        artworkStatus = "Downloaded artwork cache cleared."
                        refreshStats()
                    }
                }
            )
            if (artworkStatus != null) {
                Spacer(Modifier.height(6.dp))
                Text(artworkStatus ?: "", style = IceType.metadata, color = tokens.accent)
            }
        }

        SettingsSection("Now Playing") {
            Text("Layout", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(9.dp))
            NowPlayingLayout.entries.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { layout ->
                        IceChip(layout.label, selected = appearance.npLayout == layout, onClick = {
                            onAppearance(appearance.copy(npLayout = layout))
                        })
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Text(
                appearance.npLayout.description,
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(6.dp))
            SettingsToggleRow(
                "Dynamic artwork background",
                "Blurred artwork and colors follow each song",
                appearance.npDynamicBackground
            ) { onAppearance(appearance.copy(npDynamicBackground = it)) }
            SettingsToggleRow(
                "Animated album artwork",
                "Gentle scale and ambient movement while playing",
                appearance.npAnimatedArtwork
            ) { onAppearance(appearance.copy(npAnimatedArtwork = it)) }
            SettingsToggleRow(
                "Ambient color extraction",
                "Dominant and complementary colors from the cover",
                appearance.npAmbientColor
            ) { onAppearance(appearance.copy(npAmbientColor = it)) }
            SettingsToggleRow(
                "Background transitions",
                "Crossfade artwork, colors and metadata between tracks",
                appearance.npTransitions
            ) { onAppearance(appearance.copy(npTransitions = it)) }
            SettingsToggleRow(
                "Reduce animations",
                "Still artwork and instant transitions",
                appearance.glass.reduceAnimations
            ) {
                onAppearance(
                    appearance.copy(glass = appearance.glass.copy(reduceAnimations = it))
                )
            }
        }

        SettingsSection("Playback") {
            var crossfade by remember(crossfadeSeconds) { mutableFloatStateOf(crossfadeSeconds.toFloat()) }
            LabeledSlider(
                label = "Crossfade",
                valueText = if (crossfade.roundToInt() == 0) "Off" else "${crossfade.roundToInt()}s",
                fraction = crossfade / 12f,
                scope = SliderScope.Playback,
                defaultFraction = 0f,
                valueFormatter = { f -> if ((f * 12f).roundToInt() == 0) "Off" else "${(f * 12f).roundToInt()}s" },
                onChange = {
                    crossfade = it * 12f
                    onCrossfade(crossfade.roundToInt())
                }
            )
            Text(
                "Fade into the next song. Shuffle and repeat choices are remembered between sessions. Crossfade and gapless playback cannot both apply — enabling one turns the other off.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            GaplessLoudnessSection(
                songs = songs,
                crossfadeSeconds = crossfadeSeconds,
                onCrossfade = onCrossfade,
                onStatus = onStatus
            )
            Spacer(Modifier.height(8.dp))
            SettingsNavRow(IceIcons.Sleep, "Sleep timer", "Stop playback after a set time", onSleepTimer)
        }

        SettingsSection("Library") {
            Text("Sort songs by", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SortMode.entries) { mode ->
                    IceChip(mode.label, selected = sortMode == mode, onClick = { onSortMode(mode) })
                }
            }
            Spacer(Modifier.height(10.dp))
            SettingsNavRow(
                IceIcons.History, "Rescan library",
                "$songCount songs · $albumCount albums · $artistCount artists indexed",
                onRescan
            )
        }

        SettingsSection("Audio") {
            SettingsNavRow(
                IceIcons.Equalizer, "Equalizer",
                "Bands, presets, bass boost and virtualizer",
                onEqualizer
            )
        }

        SettingsSection("Lyrics") {
            val context = androidx.compose.ui.platform.LocalContext.current
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var autoSearch by remember { mutableStateOf(IcePrefs.lyricsAutoSearch(context)) }
            var autoDownload by remember { mutableStateOf(IcePrefs.lyricsAutoDownload(context)) }
            var preferSynced by remember { mutableStateOf(IcePrefs.lyricsPreferSynced(context)) }
            var wifiOnly by remember { mutableStateOf(IcePrefs.lyricsWifiOnly(context)) }
            var notifLyrics by remember { mutableStateOf(IcePrefs.lyricsNotification(context)) }
            var overlayLyrics by remember { mutableStateOf(IcePrefs.lyricsOverlay(context)) }
            var overlayAlpha by remember { mutableFloatStateOf(IcePrefs.lyricsOverlayAlpha(context)) }
            var overlayFont by remember { mutableFloatStateOf(IcePrefs.lyricsOverlayFontSp(context)) }
            var fontScale by remember { mutableFloatStateOf(IcePrefs.lyricsTextScale(context)) }
            var alignment by remember { mutableStateOf(IcePrefs.lyricsAlignment(context)) }
            var globalOffset by remember { mutableFloatStateOf(IcePrefs.lyricsGlobalOffsetMs(context).toFloat()) }
            var providerPref by remember { mutableStateOf(IcePrefs.lyricsProviderPref(context)) }
            var cacheCount by remember { mutableIntStateOf(-1) }
            var overlayPermitted by remember { mutableStateOf(LyricsDisplay.canDrawOverlay(context)) }
            androidx.compose.runtime.LaunchedEffect(Unit) {
                cacheCount = LyricsRepository.cacheCount(context)
                overlayPermitted = LyricsDisplay.canDrawOverlay(context)
            }

            Text(
                "ICE finds lyrics automatically when a song starts, preferring synced lines, and caches them for offline use. Lookups use LRCLIB, a free community lyrics database; only title, artist, album and duration are sent, and only when searching.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(8.dp))
            SettingsToggleRow("Automatic lyrics search", "Search when a song starts playing", autoSearch) {
                autoSearch = it; IcePrefs.setLyricsAutoSearch(context, it)
            }
            SettingsToggleRow("Automatically download lyrics", "Cache found lyrics for offline use. Off: fetch only when you open lyrics, without saving.", autoDownload) {
                autoDownload = it; IcePrefs.setLyricsAutoDownload(context, it)
            }
            SettingsToggleRow("Prefer synchronized lyrics", "Timestamped lines that highlight with playback", preferSynced) {
                preferSynced = it; IcePrefs.setLyricsPreferSynced(context, it)
            }
            SettingsToggleRow("Search on Wi-Fi only", "Avoid mobile data for lyrics lookups", wifiOnly) {
                wifiOnly = it; IcePrefs.setLyricsWifiOnly(context, it)
            }
            // v2.14.1: bulk lyrics for the whole library.
            var bulkAuto by remember { mutableStateOf(IcePrefs.lyricsBulkAuto(context)) }
            val bulkProgress by BulkLyrics.progress.collectAsState()
            SettingsToggleRow(
                "Download all lyrics automatically",
                "Fetch missing lyrics for every song in the background, " +
                    "not only when a song plays. Saved offline; uncertain " +
                    "matches wait for your review.",
                bulkAuto
            ) {
                bulkAuto = it; IcePrefs.setLyricsBulkAuto(context, it)
                if (it) BulkLyrics.enqueue(context, force = false)
            }
            val bulkSummary = bulkProgress.summary().ifBlank {
                BulkLyrics.lastSummary(context)
            }
            if (bulkSummary.isNotBlank()) {
                Text(bulkSummary, style = IceType.metadata, color = tokens.textSecondary)
                Spacer(Modifier.height(6.dp))
            }
            if (bulkProgress.running && bulkProgress.total > 0) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { bulkProgress.fraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = tokens.accent,
                    trackColor = tokens.surfaceVariant
                )
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (bulkProgress.running && !bulkProgress.paused) {
                    IceButton("Pause", { BulkLyrics.pause(context) }, primary = false)
                    IceButton("Cancel", { BulkLyrics.cancel(context) }, primary = false)
                } else if (bulkProgress.paused) {
                    IceButton("Resume lyrics download", { BulkLyrics.resume(context) })
                    IceButton("Cancel", { BulkLyrics.cancel(context) }, primary = false)
                } else {
                    IceButton(
                        "Download all missing lyrics",
                        { BulkLyrics.enqueue(context, force = true) },
                        icon = IceIcons.Lyrics
                    )
                }
            }
            val bulkReview = BulkLyrics.reviewIds(context).size
            if (bulkReview > 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "$bulkReview song(s) had uncertain matches — open their " +
                        "lyrics to pick the right version.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            Spacer(Modifier.height(6.dp))
            Spacer(Modifier.height(6.dp))
            Text("Preferred source", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceChip("Automatic (LRCLIB)", providerPref == "auto", {
                    providerPref = "auto"; IcePrefs.setLyricsProviderPref(context, "auto")
                })
                IceChip("Local .lrc first", providerPref == "local", {
                    providerPref = "local"; IcePrefs.setLyricsProviderPref(context, "local")
                })
            }
            Spacer(Modifier.height(14.dp))
            LabeledSlider(
                label = "Lyrics font size",
                valueText = "${(fontScale * 100).roundToInt()}%",
                fraction = (fontScale - 0.8f) / 0.8f,
                defaultFraction = 0.25f,
                valueFormatter = { f -> "${((0.8f + f * 0.8f) * 100).roundToInt()}%" },
                onChange = {
                    fontScale = 0.8f + it * 0.8f
                    IcePrefs.setLyricsTextScale(context, fontScale)
                }
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Text alignment", style = IceType.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f))
                IceChip("Centered", alignment == "center", {
                    alignment = "center"; IcePrefs.setLyricsAlignment(context, "center")
                })
                Spacer(Modifier.width(8.dp))
                IceChip("Left", alignment == "start", {
                    alignment = "start"; IcePrefs.setLyricsAlignment(context, "start")
                })
            }
            Spacer(Modifier.height(10.dp))
            LabeledSlider(
                label = "Sync offset (all songs)",
                valueText = "${if (globalOffset >= 0) "+" else ""}${String.format(java.util.Locale.US, "%.1f", globalOffset / 1000f)}s",
                fraction = (globalOffset + 5000f) / 10000f,
                zeroFraction = 0.5f,
                defaultFraction = 0.5f,
                valueFormatter = { f ->
                    val ms = f * 10000f - 5000f
                    "${if (ms >= 0) "+" else ""}${String.format(java.util.Locale.US, "%.1f", ms / 1000f)}s"
                },
                onChange = {
                    globalOffset = it * 10000f - 5000f
                    IcePrefs.setLyricsGlobalOffsetMs(context, globalOffset.toLong())
                }
            )
            Text(
                "Per-song offsets can be adjusted inside the lyrics view.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(12.dp))
            SettingsToggleRow(
                "Notification lyrics",
                "Show the current line in a separate notification. Lock-screen visibility follows your Android notification settings.",
                notifLyrics
            ) {
                notifLyrics = it; IcePrefs.setLyricsNotification(context, it)
                if (!it) LyricsDisplay.hideAll(context)
            }
            SettingsToggleRow(
                "Lock-screen lyrics overlay",
                "Floating current line above other apps. Requires Android overlay permission; it cannot bypass a secure lock screen and may not show over one on some devices. Always-on display lyrics are not supported by Android for third-party apps.",
                overlayLyrics
            ) {
                overlayLyrics = it; IcePrefs.setLyricsOverlay(context, it)
                if (!it) LyricsDisplay.hideAll(context)
            }
            if (overlayLyrics && !overlayPermitted) {
                Spacer(Modifier.height(6.dp))
                IceButton("Grant overlay permission", onClick = {
                    try {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${context.packageName}")
                            )
                        )
                    } catch (_: Exception) {}
                }, icon = IceIcons.Lyrics, primary = false)
                Spacer(Modifier.height(6.dp))
                Text(
                    "After granting, return here — the overlay starts with the next synced line.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            if (overlayLyrics) {
                Spacer(Modifier.height(10.dp))
                LabeledSlider(
                    label = "Overlay transparency",
                    valueText = "${(overlayAlpha * 100).roundToInt()}%",
                    fraction = (overlayAlpha - 0.3f) / 0.7f,
                    onChange = {
                        overlayAlpha = 0.3f + it * 0.7f
                        IcePrefs.setLyricsOverlayAlpha(context, overlayAlpha)
                    }
                )
                LabeledSlider(
                    label = "Overlay font size",
                    valueText = "${overlayFont.roundToInt()}sp",
                    fraction = (overlayFont - 12f) / 18f,
                    onChange = {
                        overlayFont = 12f + it * 18f
                        IcePrefs.setLyricsOverlayFontSp(context, overlayFont)
                    }
                )
            }
            Spacer(Modifier.height(12.dp))
            SettingsNavRow(
                IceIcons.Trash, "Clear lyrics cache",
                if (cacheCount < 0) "Counting cached lyrics…"
                else "$cacheCount cached ${if (cacheCount == 1) "song" else "songs"} · manual lyrics are also removed",
                {
                    scope.launch {
                        LyricsRepository.clearCache(context)
                        cacheCount = 0
                    }
                }
            )
        }

        SettingsSection("Lyrics — Highlighting") {
            LyricStyleSection()
        }

        SettingsSection("Home Screen Widgets") {
            val widgetContext = androidx.compose.ui.platform.LocalContext.current
            var widgetDefaults by remember {
                mutableStateOf(IcePrefs.widgetDefaultConfig(widgetContext))
            }
            val placedCount = remember {
                WidgetKind.entries.sumOf {
                    IceWidgetUpdater.placedIds(widgetContext, it).size
                }
            }
            Text(
                "ICE widgets: Compact, Player, Large, Crystal Lyrics, Lyrics Only, Album Artwork, Playlist, Minimal and Progress Waveform. Lyrics Only shows just the lyric lines — no title, artwork or controls — with its own layout, colors and typography below. Add them from your launcher's widget picker; each one can be customized when placed and follows your theme, including BLACK & WHITE.",
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (placedCount == 0) "No ICE widgets placed yet."
                else "$placedCount ICE widget${if (placedCount == 1) "" else "s"} on your home screen.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Defaults below apply to new widgets and any widget you have not customized. The waveform is a progress representation of the track, not a live spectrum, so it stays battery-friendly. Crystal Lyrics shows your real cached synced lyrics in a deep-blue liquid crystal material (Blue Crystal, Artwork Ambient, Dark Crystal and Clear Crystal presets, hue-wheel tint and saved presets in the widget options below) and updates as lines change.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(14.dp))
            WidgetConfigEditor(
                kind = null,
                config = widgetDefaults,
                onChange = { updated ->
                    widgetDefaults = updated
                    IcePrefs.setWidgetDefaultConfig(widgetContext, updated)
                    IceWidgetUpdater.update(widgetContext)
                },
                showPlaylistPicker = false
            )
            Spacer(Modifier.height(12.dp))
            LyricsOnlyWidgetSettingsSection()
            Spacer(Modifier.height(12.dp))
            IceButton(
                "Refresh widgets",
                {
                    IceWidgetUpdater.invalidatePlacedCache()
                    IceWidgetUpdater.refreshAsyncData(widgetContext)
                    IceWidgetUpdater.update(widgetContext)
                },
                primary = false
            )
        }

        SettingsSection("Music Library") {
            SettingsNavRow(
                IceIcons.Folder, "Preservation & Backup",
                "Artwork, lyrics, favorites, playlists, Wrapped, settings",
                onOpenPreservation
            )
            SettingsNavRow(
                IceIcons.Artist, "Artist Intelligence",
                "Artist profiles, biographies, discography & photos",
                onOpenArtistIntelligence
            )
            SettingsNavRow(
                IceIcons.Check, "Library Health",
                "Missing or corrupted files, broken playlists, orphan metadata",
                onOpenLibraryHealth
            )
            SettingsNavRow(
                IceIcons.Folder, "Library Filters",
                "Folders, minimum duration, ringtones & recordings",
                onOpenLibraryFilters
            )
            SettingsNavRow(
                IceIcons.Copy, "Duplicate Finder",
                "Find duplicate recordings and review copies to delete",
                onOpenDuplicates
            )
        }

        SettingsSection("Music Statistics") {
            SettingsSection("ICE Sound Search") {
                SettingsNavRow(
                    IceIcons.Mic, "Sound Search",
                    "Identify nearby music or hum a melody · provider setup & privacy",
                    onOpenSoundSearch
                )
            }
            WrappedSettingsSection(songs = songs, onOpenWrapped = onOpenWrapped)
        }

        SettingsSection("About ICE") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IceWordmark()
                Spacer(Modifier.weight(1f))
                Text("Version 2.14.0", style = IceType.caption, color = tokens.textTertiary)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "ICE plays your local library offline, with no accounts and no tracking. Network use is limited to optional automatic lyrics lookup via LRCLIB, album artwork discovery via the iTunes Search API and MusicBrainz / Cover Art Archive, Discover searches, previews and audio downloads from YouTube (via yt-dlp, which updates itself from GitHub), Internet Archive and ccMixter, and links you paste or share into the importer. Links pasted into the importer show official YouTube metadata. Your library, favorites, playlists and listening history never leave this device.",
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Background playback, lock-screen and Bluetooth controls, a full home-screen widget collection (players, Crystal Lyrics, artwork, playlist, minimal and progress waveform) and Android Auto browsing are built in. Typeface: Manrope (SIL Open Font License).",
                style = IceType.body, color = tokens.textSecondary
            )
        }
    }
}

private fun Color.luminanceSafe(): Float =
    0.299f * red + 0.587f * green + 0.114f * blue

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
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
            shape = RoundedCornerShape(tokens.radius(26.dp)),
            strong = false
        ) {
            Column(Modifier.padding(18.dp)) { content() }
        }
    }
}

@Composable
private fun ThemePreviewCard(
    theme: IceThemeId,
    systemDark: Boolean,
    bwVariant: BlackWhiteVariant = BlackWhiteVariant.Balanced,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalIce.current
    val preview = previewTokens(theme, systemDark, bwVariant)
    Column(
        modifier
            .clip(RoundedCornerShape(tokens.radius(20.dp)))
            .background(preview.background)
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) tokens.accent else tokens.hairline,
                RoundedCornerShape(tokens.radius(20.dp))
            )
            .clickable(role = Role.Button) { onClick() }
            .padding(13.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp))
                    .background(Brush.linearGradient(listOf(preview.accent, preview.accentSecondary))),
                contentAlignment = Alignment.Center
            ) {
                Icon(IceIcons.Crystal, contentDescription = null, tint = preview.onAccent, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.weight(1f))
            if (selected) {
                Box(
                    Modifier.size(22.dp).clip(CircleShape).background(tokens.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(IceIcons.Check, contentDescription = null, tint = tokens.onAccent, modifier = Modifier.size(13.dp))
                }
            }
        }
        Spacer(Modifier.height(11.dp))
        Box(
            Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(999.dp))
                .background(preview.textPrimary.copy(alpha = 0.85f))
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth(0.62f).height(7.dp).clip(RoundedCornerShape(999.dp))
                .background(preview.textSecondary.copy(alpha = 0.7f))
        )
        Spacer(Modifier.height(12.dp))
        Text(theme.label, style = IceType.songTitle.copy(fontSize = 13.5.sp), color = preview.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(theme.description, style = IceType.caption.copy(fontSize = 11.sp), color = preview.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}


/**
 * Global Custom Default Artwork (v2.8): one user image used only where a
 * song/album has no artwork of its own. Manual and retrieved artwork always
 * win; removing it returns to empty transparent artwork.
 */
@Composable
private fun GlobalArtworkSettings() {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val artworkVersion by ArtworkEngine.version.collectAsState()
    var config by remember { mutableStateOf(GlobalArtworkStore.config(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    var pendingUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var pendingBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var pendingInfo by remember { mutableStateOf<String?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var currentBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val unavailable = config.isConfigured && !GlobalArtworkStore.isAvailable(context)

    LaunchedEffect(config.version, artworkVersion) {
        config = GlobalArtworkStore.config(context)
        currentBitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (GlobalArtworkStore.isAvailable(context)) {
                GlobalArtworkStore.bitmap(context, 512)
            } else null
        }
    }

    // Shared by the Photo Picker and the file-browser fallback. Decoding
    // (single capped read + dual platform decoders + SVG/TIFF) runs on IO;
    // failures surface their specific reason instead of a generic message.
    val onImagePicked: (android.net.Uri) -> Unit = { uri ->
        pendingUri = uri
        pendingBitmap = null
        pendingInfo = null
        status = null
        previewLoading = true
        scope.launch {
            val result = kotlinx.coroutines.withContext(
                kotlinx.coroutines.Dispatchers.IO
            ) { GlobalArtworkStore.previewResult(context, uri, 512) }
            previewLoading = false
            when (result) {
                is ArtworkDecodeResult.Success -> {
                    pendingBitmap = result.bitmap
                    pendingInfo = "${result.format.label} · " +
                        "${result.sourceWidth}×${result.sourceHeight}"
                }
                is ArtworkDecodeResult.Failure -> {
                    pendingUri = null
                    status = result.message
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onImagePicked(uri)
    }
    // Fallback for images the Photo Picker hides (SVG/TIFF files, some
    // HEIC in Downloads): browse storage directly via SAF.
    val fileBrowser = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImagePicked(uri)
    }

    fun refresh(message: String?) {
        config = GlobalArtworkStore.config(context)
        status = message
    }

    Text(
        "Choose one image ICE uses wherever a song or album has no artwork of its own. " +
            "Songs with embedded, downloaded or individually chosen covers always keep them — " +
            "the global image only fills gaps, everywhere artwork appears.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        val corner = if (config.cornerRadiusDp >= 0f) {
            config.cornerRadiusDp.dp
        } else {
            tokens.radius(18.dp)
        }
        Box(
            Modifier.size(84.dp)
                .clip(RoundedCornerShape(corner))
                .background(tokens.surfaceVariant)
                .border(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(tokens.glassBorderTop, tokens.glassBorderBottom)
                    ),
                    RoundedCornerShape(corner)
                ),
            contentAlignment = Alignment.Center
        ) {
            val bmp = currentBitmap
            if (bmp != null && !unavailable) {
                androidx.compose.foundation.Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Global default artwork preview",
                    modifier = Modifier.matchParentSize(),
                    contentScale = when (config.mode) {
                        GlobalArtworkDisplayMode.Fit -> ContentScale.Fit
                        else -> ContentScale.Crop
                    },
                    alignment = if (config.mode == GlobalArtworkDisplayMode.Fill) {
                        Alignment.TopCenter
                    } else Alignment.Center
                )
            } else {
                Icon(
                    IceIcons.Sparkle, contentDescription = null,
                    tint = tokens.textTertiary, modifier = Modifier.size(30.dp)
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "Global Default Artwork",
                style = IceType.bodyMedium, color = tokens.textPrimary
            )
            Spacer(Modifier.height(3.dp))
            Text(
                when {
                    unavailable -> "Configured image is unavailable — ICE is using its " +
                        "empty transparent artwork. Choose the image again to restore it."
                    config.isConfigured -> "Configured. Used only for songs and albums " +
                        "without their own artwork."
                    else -> "Not configured. Missing artwork is shown as empty " +
                        "transparent artwork."
                },
                style = IceType.metadata, color = tokens.textSecondary
            )
        }
    }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        IceButton(
            label = if (config.isConfigured) "Change Image" else "Choose Image",
            onClick = {
                picker.launch(
                    PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            },
            modifier = Modifier.weight(1f),
            enabled = !previewLoading && !applying
        )
        if (config.isConfigured) {
            IceButton(
                label = "Remove",
                onClick = {
                    scope.launch {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            GlobalArtworkStore.remove(context, resetOptions = false)
                        }
                        refresh("Global artwork removed. Missing artwork is empty and transparent again.")
                    }
                },
                modifier = Modifier.weight(1f),
                primary = false,
                danger = true
            )
        }
    }
    Spacer(Modifier.height(9.dp))
    IceButton(
        label = "Browse Files (SVG, TIFF, HEIC…)",
        onClick = {
            fileBrowser.launch(
                arrayOf("image/*", "image/svg+xml", "image/tiff")
            )
        },
        modifier = Modifier.fillMaxWidth(),
        primary = false,
        enabled = !previewLoading && !applying
    )
    if (previewLoading) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.CircularProgressIndicator(
                color = tokens.accent, modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "Loading image…",
                style = IceType.metadata, color = tokens.textSecondary
            )
        }
    }
    if (config.isConfigured) {
        Spacer(Modifier.height(9.dp))
        IceButton(
            label = "Restore ICE Default Artwork",
            onClick = {
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        GlobalArtworkStore.remove(context, resetOptions = true)
                    }
                    refresh("ICE default artwork restored, including display options.")
                }
            },
            modifier = Modifier.fillMaxWidth(),
            primary = false
        )
        Text(
            "Remove keeps your display options for next time; Restore also resets them.",
            style = IceType.caption, color = tokens.textTertiary
        )
    }
    Spacer(Modifier.height(14.dp))
    Text("Image display mode", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(4.dp))
    Text(
        config.mode.description + ". The image is never distorted.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(9.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlobalArtworkDisplayMode.entries.forEach { mode ->
            IceChip(mode.label, config.mode == mode, {
                GlobalArtworkStore.updateDisplay(context, mode, config.cornerRadiusDp)
                refresh(null)
            })
        }
    }
    Spacer(Modifier.height(12.dp))
    Text("Corner radius", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(9.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IceChip("Design default", config.cornerRadiusDp < 0f, {
            GlobalArtworkStore.updateDisplay(context, config.mode, -1f)
            refresh(null)
        })
        IceChip("Custom", config.cornerRadiusDp >= 0f, {
            if (config.cornerRadiusDp < 0f) {
                GlobalArtworkStore.updateDisplay(context, config.mode, 18f)
                refresh(null)
            }
        })
    }
    if (config.cornerRadiusDp >= 0f) {
        LabeledSlider(
            label = "Corner radius",
            valueText = "${config.cornerRadiusDp.roundToInt()} dp",
            fraction = config.cornerRadiusDp / 48f,
            onChange = { fraction ->
                GlobalArtworkStore.updateDisplay(
                    context, config.mode, (fraction * 48f).coerceIn(0f, 48f)
                )
                config = GlobalArtworkStore.config(context)
            },
            plain = true,
            valueFormatter = { "${(it * 48f).roundToInt()} dp" }
        )
    }
    if (status != null) {
        Spacer(Modifier.height(8.dp))
        Text(status ?: "", style = IceType.metadata, color = tokens.accent)
    }

    // Preview-before-apply.
    val uriToApply = pendingUri
    val preview = pendingBitmap
    if (uriToApply != null && preview != null) {
        Dialog(onDismissRequest = {
            if (!applying) {
                pendingUri = null
                pendingBitmap = null
                pendingInfo = null
            }
        }) {
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(tokens.radius(28.dp)),
                strong = true
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text(
                        "Use as global default artwork?",
                        style = IceType.sectionTitle, color = tokens.textPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Shown only where a song or album has no artwork of its own. " +
                            "A copy is stored inside ICE, so it keeps working if the " +
                            "original photo is deleted.",
                        style = IceType.metadata, color = tokens.textSecondary
                    )
                    val info = pendingInfo
                    if (info != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            info,
                            style = IceType.caption, color = tokens.textTertiary
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    val previewCorner = if (config.cornerRadiusDp >= 0f) {
                        config.cornerRadiusDp.dp
                    } else {
                        tokens.radius(18.dp)
                    }
                    Box(
                        Modifier.size(220.dp)
                            .align(Alignment.CenterHorizontally)
                            .clip(RoundedCornerShape(previewCorner))
                            .background(tokens.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.foundation.Image(
                            bitmap = preview.asImageBitmap(),
                            contentDescription = "Selected image preview",
                            modifier = Modifier.matchParentSize(),
                            contentScale = when (config.mode) {
                                GlobalArtworkDisplayMode.Fit -> ContentScale.Fit
                                else -> ContentScale.Crop
                            },
                            alignment = if (config.mode ==
                                GlobalArtworkDisplayMode.Fill
                            ) Alignment.TopCenter else Alignment.Center
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        GlobalArtworkDisplayMode.entries.forEach { mode ->
                            IceChip(mode.label, config.mode == mode, {
                                GlobalArtworkStore.updateDisplay(
                                    context, mode, config.cornerRadiusDp
                                )
                                config = GlobalArtworkStore.config(context)
                            })
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        IceButton(
                            label = "Cancel",
                            onClick = {
                                pendingUri = null
                                pendingBitmap = null
                                pendingInfo = null
                            },
                            modifier = Modifier.weight(1f),
                            primary = false,
                            enabled = !applying
                        )
                        IceButton(
                            label = if (applying) "Applying…" else "Apply",
                            onClick = {
                                applying = true
                                scope.launch {
                                    val error = kotlinx.coroutines.withContext(
                                        kotlinx.coroutines.Dispatchers.IO
                                    ) { GlobalArtworkStore.applyImage(context, uriToApply) }
                                    applying = false
                                    pendingUri = null
                                    pendingBitmap = null
                                    pendingInfo = null
                                    refresh(
                                        error ?: "Global default artwork applied everywhere " +
                                            "artwork is missing."
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                            enabled = !applying
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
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

@Composable
private fun SettingsNavRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radius(18.dp)))
            .clickable(role = Role.Button) { onClick() }
            .padding(vertical = 11.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(tokens.radius(13.dp)))
                .background(tokens.accent.copy(alpha = 0.13f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(21.dp))
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(subtitle, style = IceType.metadata, color = tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(IceIcons.ChevronRight, contentDescription = null, tint = tokens.textTertiary, modifier = Modifier.size(20.dp))
    }
}

// ---------------------------------------------------------------------------
// Mini player
// ---------------------------------------------------------------------------

@Composable
fun MiniPlayer(
    title: String,
    artist: String,
    song: Song?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onExpand: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit
) {
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        shape = RoundedCornerShape(tokens.radius(24.dp)),
        strong = true
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) { onExpand() }
                    .padding(start = 10.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Artwork(song, 50.dp, corner = 13.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = IceType.songTitle.copy(fontSize = 14.5.sp), color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(artist, style = IceType.metadata.copy(fontSize = 12.5.sp), color = tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                GlassIconButton(
                    if (isPlaying) IceIcons.Pause else IceIcons.Play,
                    if (isPlaying) "Pause" else "Play",
                    onPlayPause,
                    size = 48.dp, iconSize = 23.dp, primary = true
                )
                Spacer(Modifier.width(6.dp))
                GlassIconButton(
                    IceIcons.Next, "Next track", onNext,
                    size = 44.dp, iconSize = 21.dp, glass = false, tint = tokens.textPrimary
                )
            }
            val fraction = if (durationMs > 0) {
                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else 0f
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    .height(2.5.dp).clip(RoundedCornerShape(999.dp))
                    .background(tokens.textPrimary.copy(alpha = 0.12f))
            ) {
                Box(
                    Modifier.fillMaxWidth(fraction).height(2.5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(tokens.accent)
                )
            }
            Spacer(Modifier.height(9.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// Now Playing
// ---------------------------------------------------------------------------

@Composable
fun NowPlayingScreen(
    title: String,
    artist: String,
    album: String,
    song: Song?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    shuffle: Boolean,
    repeatMode: Int,
    isFavorite: Boolean,
    appearance: AppearanceState,
    onClose: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFavorite: () -> Unit,
    onQueue: () -> Unit,
    onLyrics: () -> Unit,
    onEqualizer: () -> Unit,
    onSleep: () -> Unit,
    onShare: () -> Unit,
    onSpeed: () -> Unit,
    onViewArtist: () -> Unit = {}
) {
    val tokens = LocalIce.current
    val layout = appearance.npLayout
    val dynamic = appearance.dynamicColor && appearance.npDynamicBackground
    val palette = rememberArtworkPalette(song, dynamic && appearance.npAmbientColor)
    val configuration = LocalConfiguration.current
    val compact = configuration.screenHeightDp < 700
    // Actual configured playback-slider height, reserved by the
    // Cinematic/Immersive fit math (geometry ranges 44-176dp).
    val playbackSliderConfig = LocalSliderStudio.current?.state?.configFor(SliderScope.Playback)
    val progressHeightDp = playbackSliderConfig?.let {
        sliderHeightDp(it) + it.spacingDp
    } ?: 44f
    val animate = appearance.npAnimatedArtwork && tokens.animationScale > 0f
    val transitionMs = if (appearance.npTransitions && tokens.animationScale > 0f) {
        (520 * tokens.animationScale).toInt().coerceAtLeast(120)
    } else 1

    // Smoothly interpolated ambient colors between tracks.
    val dominantTarget = (palette?.first ?: tokens.glassTint)
        .let { if (tokens.monochrome) it.toGrayscale() else it }
    val complementaryTarget = (palette?.second ?: tokens.accentSecondary)
        .let { if (tokens.monochrome) it.toGrayscale() else it }
    val dominant by animateColorAsState(dominantTarget, tween(transitionMs), label = "dominant")
    val complementary by animateColorAsState(complementaryTarget, tween(transitionMs), label = "complementary")
    val seekAccent = if (dynamic && palette != null) dominant else tokens.accent

    // Gentle ambient drift for immersive/cinematic backgrounds.
    val drift = if (animate && (layout == NowPlayingLayout.Cinematic || layout == NowPlayingLayout.Immersive)) {
        val transition = rememberInfiniteTransition(label = "ambientDrift")
        val value by transition.animateFloat(
            initialValue = -14f,
            targetValue = 14f,
            animationSpec = infiniteRepeatable(
                animation = tween((14000 / tokens.animationScale.coerceAtLeast(0.2f)).toInt()),
                repeatMode = RepeatMode.Reverse
            ),
            label = "ambientDriftValue"
        )
        value
    } else 0f

    Box(Modifier.fillMaxSize().background(tokens.background)) {
        // Dynamic artwork backdrop: crossfading blurred artwork (RenderEffect
        // blur on API 31+, graceful no-op below) over ambient gradients.
        if (dynamic) {
            AnimatedContent(
                targetState = song,
                transitionSpec = {
                    fadeIn(tween(transitionMs)) togetherWith fadeOut(tween(transitionMs))
                },
                label = "npBackdrop"
            ) { shownSong ->
                val shownBitmap = rememberArtwork(shownSong, 1024)
                if (shownBitmap != null) {
                    androidx.compose.foundation.Image(
                        bitmap = shownBitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize()
                            .graphicsLayer {
                                scaleX = 1.18f; scaleY = 1.18f
                                translationX = drift
                                alpha = if (tokens.isDark) 0.50f else 0.34f
                            }
                            .blur(tokens.backdropBlurDp.dp),
                        contentScale = ContentScale.Crop,
                        colorFilter = if (tokens.monochrome) {
                            androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                                androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) }
                            )
                        } else null
                    )
                } else {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        dominant.copy(alpha = if (tokens.isDark) 0.34f else 0.18f),
                        complementary.copy(alpha = if (tokens.isDark) 0.16f else 0.08f),
                        tokens.background.copy(alpha = 0.62f),
                        tokens.background
                    )
                )
            )
        )
        @Composable
        fun Header() {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassIconButton(IceIcons.ChevronDown, "Close player", onClose)
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "NOW PLAYING",
                        style = IceType.caption.copy(letterSpacing = 2.sp, fontWeight = FontWeight.Bold),
                        color = tokens.textTertiary
                    )
                    if (album.isNotBlank()) {
                        Text(
                            album, style = IceType.caption, color = tokens.textSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                GlassIconButton(IceIcons.Queue, "Queue", onQueue)
            }
        }

        @Composable
        fun ArtworkBlock(size: androidx.compose.ui.unit.Dp, corner: androidx.compose.ui.unit.Dp) {
            val scale by animateFloatAsState(
                targetValue = when {
                    !animate -> 1f
                    isPlaying -> 1f
                    else -> 0.965f
                },
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 300f),
                label = "artworkScale"
            )
            Box(contentAlignment = Alignment.Center) {
                // Ambient glow sampled from the artwork.
                if (dynamic && layout != NowPlayingLayout.Minimal) {
                    Box(
                        Modifier.size(size * 1.08f)
                            .background(
                                Brush.radialGradient(
                                    listOf(dominant.copy(alpha = 0.45f), Color.Transparent)
                                ),
                                CircleShape
                            )
                    )
                }
                AnimatedContent(
                    targetState = song,
                    transitionSpec = {
                        fadeIn(tween(transitionMs)) togetherWith fadeOut(tween(transitionMs))
                    },
                    label = "npArtwork"
                ) { shownSong ->
                    Box(
                        Modifier.graphicsLayer {
                            scaleX = scale; scaleY = scale
                            translationX = drift * 0.35f
                        }
                    ) {
                        Artwork(shownSong, size, corner = corner)
                    }
                }
            }
        }

        @Composable
        fun Metadata(centered: Boolean) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
                ) {
                    AnimatedContent(
                        targetState = title to artist,
                        transitionSpec = {
                            fadeIn(tween(transitionMs)) togetherWith fadeOut(tween(transitionMs))
                        },
                        label = "npMetadata"
                    ) { (shownTitle, shownArtist) ->
                        Column(
                            horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
                        ) {
                            Text(
                                shownTitle,
                                style = IceType.display.copy(
                                    fontSize = if (layout == NowPlayingLayout.Minimal) 22.sp else 25.sp,
                                    lineHeight = 30.sp
                                ),
                                color = tokens.textPrimary, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = if (centered) TextAlign.Center else TextAlign.Start
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                listOf(shownArtist, album).filter { it.isNotBlank() }.joinToString(" · "),
                                style = IceType.bodyMedium.copy(fontSize = 15.sp),
                                color = tokens.textSecondary, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) { onViewArtist() }
                                    .semantics {
                                        contentDescription =
                                            "View artist $shownArtist"
                                    }
                                    .padding(vertical = 2.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                GlassIconButton(
                    if (isFavorite) IceIcons.HeartFilled else IceIcons.Heart,
                    if (isFavorite) "Remove from favorites" else "Add to favorites",
                    onToggleFavorite,
                    size = 50.dp, iconSize = 23.dp,
                    tint = if (isFavorite) tokens.accent else tokens.textPrimary
                )
            }
        }

        @Composable
        fun SeekBlock() {
            val fraction = if (durationMs > 0) {
                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else 0f
            IceSlider(
                fraction = fraction,
                onSeek = { if (durationMs > 0) onSeek((it * durationMs).toLong()) },
                enabled = durationMs > 0,
                accent = seekAccent,
                scope = SliderScope.Playback,
                description = "Playback progress",
                waveformSeed = song?.id?.toInt() ?: 0,
                valueFormatter = { f -> formatDuration((f * durationMs).toLong()) }
            )
            Row(Modifier.fillMaxWidth()) {
                Text(formatDuration(positionMs), style = IceType.timer, color = tokens.textSecondary)
                Spacer(Modifier.weight(1f))
                Text(formatDuration(durationMs), style = IceType.timer, color = tokens.textTertiary)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (durationMs > 0) "-${formatDuration((durationMs - positionMs).coerceAtLeast(0))}" else "0:00",
                    style = IceType.timer, color = tokens.textTertiary
                )
            }
        }

        @Composable
        fun Transport() {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GlassIconButton(
                    IceIcons.Shuffle, "Shuffle", onToggleShuffle,
                    size = 50.dp, iconSize = 22.dp, active = shuffle, glass = layout == NowPlayingLayout.LiquidGlass,
                    tint = if (shuffle) tokens.accent else tokens.textSecondary
                )
                GlassIconButton(
                    IceIcons.Previous, "Previous track", onPrevious,
                    size = 58.dp, iconSize = 30.dp, glass = layout == NowPlayingLayout.LiquidGlass
                )
                GlassIconButton(
                    if (isPlaying) IceIcons.Pause else IceIcons.Play,
                    if (isPlaying) "Pause" else "Play",
                    onPlayPause,
                    size = 76.dp, iconSize = 34.dp, primary = true
                )
                GlassIconButton(
                    IceIcons.Next, "Next track", onNext,
                    size = 58.dp, iconSize = 30.dp, glass = layout == NowPlayingLayout.LiquidGlass
                )
                GlassIconButton(
                    if (repeatMode == 1) IceIcons.RepeatOne else IceIcons.Repeat,
                    "Repeat", onCycleRepeat,
                    size = 50.dp, iconSize = 22.dp, active = repeatMode != 0,
                    glass = layout == NowPlayingLayout.LiquidGlass,
                    tint = if (repeatMode != 0) tokens.accent else tokens.textSecondary
                )
            }
        }

        @Composable
        fun ActionsRow() {
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(tokens.radius(24.dp)),
                strong = true
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    PlayerAction(IceIcons.Lyrics, "Lyrics", onLyrics)
                    PlayerAction(IceIcons.Equalizer, "Equalizer", onEqualizer)
                    PlayerAction(IceIcons.Sleep, "Sleep", onSleep)
                    PlayerAction(IceIcons.Speed, "Speed", onSpeed)
                    PlayerAction(IceIcons.Share, "Share", onShare)
                }
            }
        }

        when (layout) {
            // LiquidGlass and Minimal keep their existing scrolling
            // column exactly as before (v2.10 fit work is only for
            // Cinematic/Immersive below).
            NowPlayingLayout.LiquidGlass, NowPlayingLayout.Minimal -> Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
            ) {
                if (layout == NowPlayingLayout.LiquidGlass) {
                    // Reference layout: one thick-edged translucent panel with
                    // the swirling backdrop visible through it.
                    Spacer(Modifier.height(14.dp))
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(tokens.radius(38.dp)),
                        strong = true
                    ) {
                        Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                            Header()
                            Spacer(Modifier.height(if (compact) 16.dp else 26.dp))
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                ArtworkBlock(
                                    size = minOf(configuration.screenWidthDp - 150, if (compact) 220 else 290).dp,
                                    corner = 26.dp
                                )
                            }
                            Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
                            Metadata(centered = true)
                            Spacer(Modifier.height(12.dp))
                            SeekBlock()
                            Spacer(Modifier.height(10.dp))
                            Transport()
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    ActionsRow()
                    Spacer(Modifier.height(26.dp))
                } else {
                    Header()
                    Spacer(Modifier.height(if (compact) 24.dp else 44.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ArtworkBlock(size = if (compact) 170.dp else 210.dp, corner = 20.dp)
                    }
                    Spacer(Modifier.height(30.dp))
                    Metadata(centered = false)
                    Spacer(Modifier.height(18.dp))
                    SeekBlock()
                    Spacer(Modifier.height(14.dp))
                    Transport()
                    Spacer(Modifier.height(22.dp))
                    ActionsRow()
                    Spacer(Modifier.height(26.dp))
                }
            }
            // Cinematic / Immersive (v2.10): sized from the actual
            // available window (after insets) by computeNowPlayingFit,
            // so the whole player fits without scrolling on normal
            // phones. Scrolling remains only as the short-window /
            // extreme-font-scale fallback the fit math flags.
            NowPlayingLayout.Cinematic, NowPlayingLayout.Immersive -> {
                val immersive = layout == NowPlayingLayout.Immersive
                val artworkCorner = if (immersive) 30.dp else 32.dp

                @Composable
                fun MetadataSeekTransport(fit: NowPlayingFit) {
                    if (immersive) {
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(tokens.radius(30.dp)),
                            strong = true
                        ) {
                            Column(
                                Modifier.padding(
                                    horizontal = 20.dp,
                                    vertical = (fit.panelVerticalPaddingDp / 2f).dp
                                )
                            ) {
                                Metadata(centered = false)
                                Spacer(Modifier.height(fit.metadataToSeekDp.dp))
                                SeekBlock()
                                Spacer(Modifier.height(fit.seekToTransportDp.dp))
                                Transport()
                            }
                        }
                    } else {
                        Metadata(centered = !fit.landscapeColumns)
                        Spacer(Modifier.height(fit.metadataToSeekDp.dp))
                        SeekBlock()
                        Spacer(Modifier.height(fit.seekToTransportDp.dp))
                        Transport()
                    }
                }

                BoxWithConstraints(
                    Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                ) {
                    val fit = computeNowPlayingFit(
                        availableWidthDp = maxWidth.value,
                        availableHeightDp = maxHeight.value,
                        layout = if (immersive) FitLayout.Immersive else FitLayout.Cinematic,
                        fontScale = LocalDensity.current.fontScale,
                        progressHeightDp = progressHeightDp,
                        hasAmbientGlow = dynamic,
                        landscape = maxWidth > maxHeight
                    )
                    when {
                        fit.landscapeColumns && !fit.needsScroll -> Column(
                            Modifier.fillMaxSize()
                                .padding(horizontal = fit.horizontalPaddingDp.dp)
                        ) {
                            Header()
                            Spacer(Modifier.height(fit.afterHeaderDp.dp))
                            Row(
                                Modifier.fillMaxWidth().weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.width(fit.artworkDp.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    ArtworkBlock(fit.artworkDp.dp, artworkCorner)
                                }
                                Spacer(Modifier.width(fit.columnGapDp.dp))
                                Column(Modifier.weight(1f)) {
                                    MetadataSeekTransport(fit)
                                    Spacer(Modifier.height(fit.beforeActionsDp.dp))
                                    ActionsRow()
                                }
                            }
                            Spacer(Modifier.height(fit.bottomDp.dp))
                        }
                        else -> {
                            val scrollState = rememberScrollState()
                            Column(
                            Modifier.fillMaxSize()
                                .then(
                                    if (fit.needsScroll) {
                                        Modifier.verticalScroll(scrollState)
                                    } else Modifier
                                )
                                .padding(horizontal = fit.horizontalPaddingDp.dp)
                        ) {
                            Header()
                            Spacer(Modifier.height(fit.afterHeaderDp.dp))
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                ArtworkBlock(fit.artworkDp.dp, artworkCorner)
                            }
                            Spacer(Modifier.height(fit.afterArtworkDp.dp))
                            MetadataSeekTransport(fit)
                            // Distribute leftover height above the bottom
                            // actions so they anchor to the window bottom
                            // on tall phones instead of leaving a void.
                            if (!fit.needsScroll && fit.slackDp > 1f) {
                                Spacer(Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(fit.beforeActionsDp.dp))
                            ActionsRow()
                            Spacer(Modifier.height(fit.bottomDp.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val tokens = LocalIce.current
    Column(
        Modifier.clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, tint = tokens.textPrimary, modifier = Modifier.size(23.dp))
        Spacer(Modifier.height(5.dp))
        Text(label, style = IceType.caption.copy(fontSize = 11.sp), color = tokens.textSecondary)
    }
}

// ---------------------------------------------------------------------------
// Permission / loading / empty library
// ---------------------------------------------------------------------------

@Composable
fun PermissionScreen(onGrant: () -> Unit) {
    val tokens = LocalIce.current
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        IceWordmark()
        Spacer(Modifier.height(36.dp))
        GlassSurface(shape = CircleShape, strong = true) {
            Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                Icon(IceIcons.Note, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(46.dp))
            }
        }
        Spacer(Modifier.height(26.dp))
        Text(
            "Your music, beautifully offline",
            style = IceType.screenTitle, color = tokens.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "ICE needs access to audio on this device to scan and play your local library. Playback is fully offline; optional lyrics and artwork lookup can be turned off in Settings.",
            style = IceType.body, color = tokens.textSecondary, textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(28.dp))
        IceButton("Allow music access", onClick = onGrant, icon = IceIcons.Check)
    }
}

@Composable
fun LoadingScreen() {
    val tokens = LocalIce.current
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        IceWordmark()
        Spacer(Modifier.height(26.dp))
        androidx.compose.material3.CircularProgressIndicator(color = tokens.accent)
        Spacer(Modifier.height(16.dp))
        Text("Scanning your library…", style = IceType.body, color = tokens.textSecondary)
    }
}
