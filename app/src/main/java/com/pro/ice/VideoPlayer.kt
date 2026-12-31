package com.pro.ice

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context.AUDIO_SERVICE
import android.media.AudioManager
import android.util.Rational
import android.graphics.Bitmap
import android.util.Size
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TrackSelectionDialogBuilder
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

data class IceVideo(
    val mediaStoreId: Long,
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mimeType: String,
    val folder: String,
    val dateAdded: Long
) {
    val displayDuration: String
        get() {
            val seconds = durationMs / 1000
            return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
        }
}

/** MediaStore-backed local video discovery. No broad file-system access is requested. */
object VideoLibraryScanner {
    suspend fun scan(context: Context): List<IceVideo> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = buildList {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.DISPLAY_NAME)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.SIZE)
            add(MediaStore.Video.Media.MIME_TYPE)
            add(MediaStore.Video.Media.DATE_ADDED)
            if (Build.VERSION.SDK_INT >= 29) add(MediaStore.Video.Media.RELATIVE_PATH)
        }.toTypedArray()
        val result = mutableListOf<IceVideo>()
        context.contentResolver.query(
            collection, projection, null, null,
            "${MediaStore.Video.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val pathCol = cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                result += IceVideo(
                    mediaStoreId = id,
                    uri = android.content.ContentUris.withAppendedId(collection, id),
                    name = cursor.getString(nameCol) ?: "Untitled video",
                    durationMs = cursor.getLong(durationCol),
                    sizeBytes = cursor.getLong(sizeCol),
                    mimeType = cursor.getString(mimeCol).orEmpty(),
                    folder = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else "",
                    dateAdded = cursor.getLong(dateCol)
                )
            }
        }
        result
    }
}

object VideoPlaybackManager {
    fun resumePosition(context: Context, uri: Uri): Long =
        context.getSharedPreferences("ice_video_positions", Context.MODE_PRIVATE)
            .getLong(uri.toString(), 0L)

    fun savePosition(context: Context, uri: Uri, position: Long) {
        context.getSharedPreferences("ice_video_positions", Context.MODE_PRIVATE)
            .edit().putLong(uri.toString(), position.coerceAtLeast(0L)).apply()
    }

    fun recordHistory(context: Context, uri: Uri) {
        val prefs = context.getSharedPreferences("ice_video_positions", Context.MODE_PRIVATE)
        val next = (listOf(uri.toString()) + prefs.getString("history", "").orEmpty()
            .split("\n").filter { it.isNotBlank() && it != uri.toString() }).take(40)
        prefs.edit().putString("history", next.joinToString("\n")).apply()
    }

    fun history(context: Context): List<String> = context
        .getSharedPreferences("ice_video_positions", Context.MODE_PRIVATE)
        .getString("history", "").orEmpty().split("\n").filter { it.isNotBlank() }
}

private fun videoPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
    else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
private fun VideoThumbnail(video: IceVideo, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, video.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    context.contentResolver.loadThumbnail(video.uri, Size(256, 144), null)
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        context.contentResolver,
                        video.mediaStoreId,
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null
                    )
                }
            }.getOrNull()
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = "Thumbnail for ${video.name}",
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(LocalIce.current.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Text("▶", color = LocalIce.current.accent, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun VideoLibraryScreen() {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    var permissionGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, videoPermission()) == PackageManager.PERMISSION_GRANTED)
    }
    var videos by remember { mutableStateOf<List<IceVideo>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<IceVideo?>(null) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var playbackSpeed by remember { mutableStateOf(1f) }
    var resizeMode by remember { mutableStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var fullScreen by remember { mutableStateOf(false) }
    var subtitleUri by remember { mutableStateOf<Uri?>(null) }
    var gestureHint by remember { mutableStateOf<String?>(null) }
    val activity = context as? Activity
    val player = remember { ExoPlayer.Builder(context).build() }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            subtitleUri = uri
            val subtitle = MediaItem.SubtitleConfiguration.Builder(uri)
                .setMimeType(if (uri.toString().substringBefore('?').endsWith(".vtt", true)) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
                .setLanguage("und")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            selected?.let { video ->
                val subtitleItem = MediaItem.Builder().setUri(video.uri)
                    .setSubtitleConfigurations(listOf(subtitle)).build()
                player.setMediaItem(subtitleItem)
                player.prepare()
                val resume = VideoPlaybackManager.resumePosition(context, video.uri)
                if (resume > 0L && resume < video.durationMs) player.seekTo(resume)
                player.playWhenReady = true
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted
        if (granted) {
            scope.launch {
                loading = true
                videos = runCatching { VideoLibraryScanner.scan(context) }.getOrDefault(emptyList())
                loading = false
            }
        }
    }

    fun refresh() {
        if (!permissionGranted) {
            permissionLauncher.launch(videoPermission())
            return
        }
        scope.launch {
            loading = true
            val result = runCatching { VideoLibraryScanner.scan(context) }
            videos = result.getOrDefault(emptyList())
            message = result.exceptionOrNull()?.localizedMessage
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        if (permissionGranted) refresh()
    }

    val latestSelected by rememberUpdatedState(selected)
    val latestVideos by rememberUpdatedState(videos)
    DisposableEffect(player) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val uri = mediaItem?.localConfiguration?.uri ?: return
                selected = latestVideos.firstOrNull { it.uri == uri } ?: latestSelected
                VideoPlaybackManager.recordHistory(context, uri)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(selected, player) {
        val active = selected ?: return@LaunchedEffect
        while (true) {
            delay(2_000L)
            VideoPlaybackManager.savePosition(context, active.uri, player.currentPosition)
        }
    }
    DisposableEffect(player) {
        onDispose {
            latestSelected?.let {
                VideoPlaybackManager.savePosition(context, it.uri, player.currentPosition)
            }
            player.release()
        }
    }

    val filtered = remember(videos, query) {
        videos.filter {
            query.isBlank() || it.name.contains(query, ignoreCase = true) ||
                it.folder.contains(query, ignoreCase = true)
        }
    }

    Column(
        Modifier.fillMaxSize().background(tokens.background)
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp)) {
            Text("ICE Video", style = IceType.screenTitle, color = tokens.textPrimary)
            Text(
                "${videos.size} videos on this device",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(12.dp))
            androidx.compose.foundation.text.BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = IceType.songTitle.copy(color = tokens.textPrimary),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(tokens.surfaceVariant).padding(horizontal = 15.dp, vertical = 13.dp),
                decorationBox = { inner ->
                    if (query.isBlank()) Text("Search videos or folders", color = tokens.textTertiary)
                    inner()
                }
            )
        }

        selected?.let { video ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                if (!fullScreen) {
                    Box(
                        Modifier.fillMaxWidth().height(235.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .pointerInput(player, video.uri) {
                                var startX = 0f
                                detectTapGestures(onDoubleTap = { point ->
                                    val jump = if (point.x < size.width / 2f) -10_000L else 10_000L
                                    player.seekTo((player.currentPosition + jump).coerceIn(0L, player.duration.coerceAtLeast(0L)))
                                    gestureHint = if (jump < 0) "−10 seconds" else "+10 seconds"
                                })
                            }
                            .pointerInput(player, video.uri) {
                                var startX = 0f
                                detectDragGestures(
                                    onDragStart = { startX = it.x },
                                    onDragEnd = { gestureHint = null },
                                    onDragCancel = { gestureHint = null },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        if (kotlin.math.abs(amount.x) > kotlin.math.abs(amount.y)) {
                                            val duration = player.duration.takeIf { it > 0L } ?: video.durationMs
                                            player.seekTo((player.currentPosition + (amount.x * 140).toLong()).coerceIn(0L, duration))
                                            gestureHint = "Seek · ${player.currentPosition / 1000}s"
                                        } else if (startX < size.width / 2f) {
                                            val window = activity?.window
                                            if (window != null) {
                                                val attrs = window.attributes
                                                attrs.screenBrightness = (if (attrs.screenBrightness < 0f) 0.5f else attrs.screenBrightness) - amount.y / 700f
                                                attrs.screenBrightness = attrs.screenBrightness.coerceIn(0.05f, 1f)
                                                window.attributes = attrs
                                            }
                                            gestureHint = "Brightness"
                                        } else {
                                            val audio = context.getSystemService(AUDIO_SERVICE) as AudioManager
                                            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                            val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (current - (amount.y / 90f).toInt()).coerceIn(0, max), 0)
                                            gestureHint = "Volume"
                                        }
                                    }
                                )
                            }
                    ) {
                        AndroidView(
                            factory = { ctx -> PlayerView(ctx).apply {
                                this.player = player
                                useController = true
                                controllerAutoShow = true
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            } },
                            update = { it.player = player; it.resizeMode = resizeMode },
                            modifier = Modifier.fillMaxSize()
                        )
                        gestureHint?.let { hint ->
                            Text(hint, color = Color.White, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp))
                                    .background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 14.dp, vertical = 9.dp))
                        }
                    }
                } else {
                    Dialog(onDismissRequest = { fullScreen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            AndroidView(factory = { ctx -> PlayerView(ctx).apply {
                                this.player = player; useController = true; controllerAutoShow = true
                                resizeMode = resizeMode
                            } }, update = { it.player = player; it.resizeMode = resizeMode }, modifier = Modifier.fillMaxSize())
                            Text("Exit full screen", color = Color.White, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.TopEnd).padding(18.dp)
                                    .clip(RoundedCornerShape(12.dp)).background(Color.DarkGray)
                                    .clickable { fullScreen = false }.padding(12.dp))
                        }
                    }
                }
                Spacer(Modifier.height(9.dp))
                Text(video.name, color = tokens.textPrimary, style = IceType.songTitle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${video.displayDuration} · ${video.mimeType.ifBlank { "Video" }}",
                    color = tokens.textSecondary, style = IceType.metadata)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(top = 8.dp)) {
                    IceChip("Back", selected = false, onClick = {
                        VideoPlaybackManager.savePosition(context, video.uri, player.currentPosition)
                        player.pause()
                        selected = null
                    })
                    IceChip("Restart", selected = false, onClick = {
                        player.seekTo(0L)
                        player.play()
                    })
                    IceChip("Next", selected = false, onClick = {
                        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                    })
                    IceChip("Fit", selected = resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT,
                        onClick = { resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT })
                    IceChip("Fill", selected = resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
                        onClick = { resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM })
                    IceChip("Full screen", selected = fullScreen, onClick = { fullScreen = true })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(top = 7.dp)) {
                    IceChip("Audio tracks", selected = false, onClick = {
                        runCatching { TrackSelectionDialogBuilder(context, "Audio tracks", player, C.TRACK_TYPE_AUDIO).build().show() }
                    })
                    IceChip("Subtitles", selected = subtitleUri != null, onClick = {
                        runCatching { TrackSelectionDialogBuilder(context, "Subtitle tracks", player, C.TRACK_TYPE_TEXT).build().show() }
                    })
                    IceChip("Add SRT/VTT", selected = false, onClick = {
                        subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream"))
                    })
                    IceChip("PiP", selected = false, onClick = {
                        if (Build.VERSION.SDK_INT >= 26 && activity != null) {
                            runCatching { activity.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) }
                        }
                    })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(top = 7.dp)) {
                    Text("Speed", color = tokens.textSecondary, style = IceType.metadata,
                        modifier = Modifier.align(Alignment.CenterVertically))
                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { speed ->
                        IceChip("${speed}x", selected = playbackSpeed == speed, onClick = {
                            playbackSpeed = speed
                            player.setPlaybackSpeed(speed)
                        })
                    }
                }
                Text("Double-tap left/right to jump 10 seconds. Swipe horizontally to seek; swipe vertically on the left for brightness and right for volume.",
                    color = tokens.textTertiary, style = IceType.caption,
                    modifier = Modifier.padding(top = 5.dp))
            }
        }

        when {
            !permissionGranted -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Allow video access", color = tokens.textPrimary, style = IceType.songTitle)
                    Text("ICE needs video-library permission to find your local videos.",
                        color = tokens.textSecondary, style = IceType.metadata)
                    Spacer(Modifier.height(12.dp))
                    IceButton("Grant permission", onClick = { permissionLauncher.launch(videoPermission()) })
                }
            }
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = tokens.accent)
            }
            filtered.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (videos.isEmpty()) "No local videos found" else "No matching videos",
                        color = tokens.textPrimary, style = IceType.songTitle)
                    Text("Videos stored on your device will appear here.",
                        color = tokens.textSecondary, style = IceType.metadata)
                    Spacer(Modifier.height(10.dp))
                    IceButton("Scan again", onClick = ::refresh)
                    message?.let { Text(it, color = tokens.danger, style = IceType.caption) }
                }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 14.dp, end = 14.dp, top = 12.dp, bottom = 30.dp
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("YOUR VIDEOS", color = tokens.textTertiary, style = IceType.caption)
                        IceChip("Refresh", selected = false, onClick = ::refresh)
                    }
                }
                items(filtered, key = { it.uri.toString() }) { video ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                            .background(tokens.surface).clickable {
                                selected = video
                                VideoPlaybackManager.recordHistory(context, video.uri)
                                val startIndex = videos.indexOfFirst { it.uri == video.uri }.coerceAtLeast(0)
                                val queue = videos.drop(startIndex).map { MediaItem.fromUri(it.uri) }
                                val resume = VideoPlaybackManager.resumePosition(context, video.uri)
                                player.setMediaItems(queue, 0, resume.coerceAtLeast(0L))
                                player.prepare()
                                player.playWhenReady = true
                            }.padding(13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VideoThumbnail(
                            video,
                            Modifier.size(76.dp, 54.dp).clip(RoundedCornerShape(12.dp))
                        )
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(video.name, color = tokens.textPrimary, style = IceType.songTitle,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${video.displayDuration} · ${DiscoveryLogic.formatBytes(video.sizeBytes)}",
                                color = tokens.textSecondary, style = IceType.metadata
                            )
                            if (video.folder.isNotBlank()) Text(
                                video.folder, color = tokens.textTertiary, style = IceType.caption,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
