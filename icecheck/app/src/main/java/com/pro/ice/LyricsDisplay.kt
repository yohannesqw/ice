package com.pro.ice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Lock-screen / notification lyrics.
 *
 * Android does not let third-party apps draw arbitrary synced lyrics on the
 * secure lock screen, and there is no public always-on-display API. The
 * reliable, supported approach implemented here:
 *  1. An optional low-importance ongoing notification showing the current
 *     line (next line in the expanded view). Whether it appears on the lock
 *     screen follows the user's own notification/lock-screen settings.
 *  2. An optional user-granted overlay window (SYSTEM_ALERT_WINDOW) with the
 *     current line. It never bypasses lock security; on many devices it
 *     simply will not show over a secure lock screen.
 * Both update only when the active line changes and never affect playback.
 */
object LyricsDisplay {
    private const val CHANNEL_ID = "ice_lyrics"
    private const val NOTIFICATION_ID = 1002
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile private var currentSongId: Long = -1L
    @Volatile private var lines: List<LyricLine> = emptyList()
    @Volatile private var songOffsetMs: Long = 0L
    @Volatile private var title: String = ""
    @Volatile private var artist: String = ""
    private var lastLineIndex: Int = Int.MIN_VALUE
    private var lastNotifiedIndex: Int = Int.MIN_VALUE
    private var overlayDismissedForSong: Long = -1L

    private var overlayView: View? = null
    private var overlayText: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    /** Called by PlaybackService on every track transition. */
    fun onTrackChanged(context: Context, query: LyricsQuery?) {
        val appContext = context.applicationContext
        lastLineIndex = Int.MIN_VALUE
        lastNotifiedIndex = Int.MIN_VALUE
        if (query == null) {
            currentSongId = -1L
            lines = emptyList()
            hideAll(appContext)
            return
        }
        // Clear the previous song's line immediately; new lines load async.
        cancelNotification(appContext)
        hideOverlay(appContext)
        currentSongId = query.songId
        title = query.title
        artist = query.artist
        lines = emptyList()
        scope.launch {
            // Auto-discovery in the background (cache-first, deduped).
            if (IcePrefs.lyricsAutoSearch(appContext) && IcePrefs.lyricsAutoDownload(appContext)) {
                LyricsRepository.ensureLyrics(appContext, query)
            }
            loadLines(appContext, query.songId)
        }
    }

    private suspend fun loadLines(context: Context, songId: Long) {
        val entity = LyricsRepository.cached(context, songId) ?: return
        if (songId != currentSongId) return
        songOffsetMs = entity.offsetMs
        lines = if (entity.synced) parseLyrics(entity.text).filter { it.timeMs != null } else emptyList()
        lastLineIndex = Int.MIN_VALUE
        lastNotifiedIndex = Int.MIN_VALUE
    }

    /** Called from the service ticker (250ms); acts only on line changes. */
    fun tick(context: Context, positionMs: Long, isPlaying: Boolean) {
        val appContext = context.applicationContext
        val wantNotification = IcePrefs.lyricsNotification(appContext)
        val wantOverlay = IcePrefs.lyricsOverlay(appContext)
        if (!wantNotification && !wantOverlay) {
            if (overlayView != null) hideOverlay(appContext)
            return
        }
        if (!isPlaying || lines.isEmpty()) {
            if (!isPlaying) {
                cancelNotification(appContext)
                hideOverlay(appContext)
                lastNotifiedIndex = Int.MIN_VALUE
            }
            return
        }
        val offset = songOffsetMs + IcePrefs.lyricsGlobalOffsetMs(appContext)
        val index = activeLyricIndex(lines, positionMs, offset)
        if (index == lastLineIndex) return
        lastLineIndex = index
        val current = lines.getOrNull(index)?.text?.takeIf { it.isNotBlank() }
        val next = lines.drop(index + 1).firstOrNull { it.text.isNotBlank() }?.text
        if (wantNotification && index != lastNotifiedIndex) {
            lastNotifiedIndex = index
            if (current != null) showNotification(appContext, current, next)
            else cancelNotification(appContext)
        }
        if (wantOverlay) {
            if (current != null && overlayDismissedForSong != currentSongId) {
                showOrUpdateOverlay(appContext, current)
            } else {
                hideOverlay(appContext)
            }
        }
    }

    fun hideAll(context: Context) {
        cancelNotification(context.applicationContext)
        hideOverlay(context.applicationContext)
    }

    // -- Notification -------------------------------------------------------

    private fun showNotification(context: Context, current: String, next: String?) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID, "Lyrics", NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Currently playing lyric line"
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                manager.createNotificationChannel(channel)
            }
            val openApp = PendingIntent.getActivity(
                context, 7,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(current)
                .setContentText("$title · $artist")
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(listOfNotNull(current, next).joinToString("\n"))
                        .setSummaryText("$title · $artist")
                )
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(openApp)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            // Notification lyrics must never affect playback.
        }
    }

    private fun cancelNotification(context: Context) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(NOTIFICATION_ID)
        } catch (_: Exception) {}
    }

    // -- Overlay ------------------------------------------------------------

    fun canDrawOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    private fun showOrUpdateOverlay(context: Context, text: String) {
        if (!canDrawOverlay(context)) return
        try {
            val alpha = IcePrefs.lyricsOverlayAlpha(context)
            val fontSp = IcePrefs.lyricsOverlayFontSp(context)
            val existing = overlayText
            if (existing != null && overlayView != null) {
                existing.text = text
                existing.textSize = fontSp
                overlayView?.alpha = alpha
                return
            }
            val density = context.resources.displayMetrics.density
            fun dp(value: Int) = (value * density).toInt()

            val textView = TextView(context).apply {
                this.text = text
                textSize = fontSp
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val closeButton = TextView(context).apply {
                this.text = "Hide"
                textSize = 12f
                setTextColor(if (IcePrefs.themeId(context) == "black_white") 0xFFFFFFFF.toInt() else 0xFFBFE9FF.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(10), dp(14), dp(10))
                setOnClickListener {
                    overlayDismissedForSong = currentSongId
                    hideOverlay(context)
                }
            }
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(if (IcePrefs.themeId(context) == "black_white") 0xE6000000.toInt() else 0xE60A1620.toInt())
                    setStroke(dp(1), if (IcePrefs.themeId(context) == "black_white") 0x66FFFFFF else 0x66BFE9FF)
                }
                this.alpha = alpha
                addView(textView)
                addView(closeButton)
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = dp(14)
                y = dp(72)
                width = context.resources.displayMetrics.widthPixels - dp(28)
            }
            // Drag vertically to reposition.
            var startY = 0f
            var startParamY = 0
            container.setOnTouchListener { view, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startY = event.rawY
                        startParamY = params.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.y = (startParamY + (event.rawY - startY)).toInt().coerceAtLeast(0)
                        try {
                            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                                .updateViewLayout(view, params)
                        } catch (_: Exception) {}
                        true
                    }
                    else -> false
                }
            }
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager.addView(container, params)
            overlayView = container
            overlayText = textView
            overlayParams = params
        } catch (_: Exception) {
            overlayView = null
            overlayText = null
            overlayParams = null
        }
    }

    private fun hideOverlay(context: Context) {
        val view = overlayView ?: return
        overlayView = null
        overlayText = null
        overlayParams = null
        try {
            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view)
        } catch (_: Exception) {}
    }
}
