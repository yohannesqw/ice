package com.pro.ice

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.PathData
import androidx.compose.ui.unit.dp

/**
 * ICE icon system: one geometric family, 24dp grid, 1.8 stroke, round caps.
 * Playback glyphs and the filled heart are solid by design (optical weight).
 */
private fun strokeIcon(name: String, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f
    ).addPath(
        pathData = PathData(block),
        pathFillType = PathFillType.NonZero,
        name = name,
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round
    ).build()

private fun fillIcon(name: String, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f
    ).addPath(
        pathData = PathData(block),
        pathFillType = PathFillType.NonZero,
        name = name,
        fill = SolidColor(Color.Black),
        stroke = null
    ).build()

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcToRelative(r, r, 0f, true, true, r * 2, 0f)
    arcToRelative(r, r, 0f, true, true, -r * 2, 0f)
    close()
}

object IceIcons {
    val Home: ImageVector by lazy {
        strokeIcon("home") {
            moveTo(4f, 11f); lineTo(12f, 4f); lineTo(20f, 11f)
            moveTo(6f, 9.5f); lineTo(6f, 20f); lineTo(18f, 20f); lineTo(18f, 9.5f)
            moveTo(10f, 20f); lineTo(10f, 14.5f); lineTo(14f, 14.5f); lineTo(14f, 20f)
        }
    }
    val Library: ImageVector by lazy {
        strokeIcon("library") {
            circle(12f, 12f, 8.5f); circle(12f, 12f, 2.6f)
        }
    }
    val Search: ImageVector by lazy {
        strokeIcon("search") {
            circle(11f, 11f, 6.5f)
            moveTo(15.8f, 15.8f); lineTo(20.5f, 20.5f)
        }
    }
    val Playlists: ImageVector by lazy {
        strokeIcon("playlists") {
            moveTo(4f, 6f); lineTo(13f, 6f)
            moveTo(4f, 11f); lineTo(13f, 11f)
            moveTo(4f, 16f); lineTo(9f, 16f)
            moveTo(16.5f, 13f); lineTo(16.5f, 19.5f)
            circle(14.2f, 19.5f, 2.3f)
            moveTo(16.5f, 13f); curveTo(18f, 12.6f, 19.5f, 13.2f, 20f, 14.5f)
        }
    }
    val Discover: ImageVector by lazy {
        strokeIcon("discover") {
            circle(12f, 12f, 8.5f)
            moveTo(15.5f, 8.5f); lineTo(13.2f, 13.2f); lineTo(8.5f, 15.5f); lineTo(10.8f, 10.8f); close()
        }
    }
    val Download: ImageVector by lazy {
        strokeIcon("download") {
            moveTo(12f, 4f); lineTo(12f, 15f)
            moveTo(7f, 10.5f); lineTo(12f, 15.5f); lineTo(17f, 10.5f)
            moveTo(4.5f, 19.5f); lineTo(19.5f, 19.5f)
        }
    }
    val Settings: ImageVector by lazy {
        strokeIcon("settings") {
            moveTo(4f, 7f); lineTo(20f, 7f); circle(9f, 7f, 2.2f)
            moveTo(4f, 12f); lineTo(20f, 12f); circle(15f, 12f, 2.2f)
            moveTo(4f, 17f); lineTo(20f, 17f); circle(7f, 17f, 2.2f)
        }
    }
    val Play: ImageVector by lazy {
        fillIcon("play") {
            moveTo(8f, 5.2f); lineTo(19f, 12f); lineTo(8f, 18.8f); close()
        }
    }
    val Pause: ImageVector by lazy {
        fillIcon("pause") {
            moveTo(7f, 5f); lineTo(10.4f, 5f); lineTo(10.4f, 19f); lineTo(7f, 19f); close()
            moveTo(13.6f, 5f); lineTo(17f, 5f); lineTo(17f, 19f); lineTo(13.6f, 19f); close()
        }
    }
    val Next: ImageVector by lazy {
        fillIcon("next") {
            moveTo(5f, 6f); lineTo(14.5f, 12f); lineTo(5f, 18f); close()
            moveTo(16.5f, 6f); lineTo(19f, 6f); lineTo(19f, 18f); lineTo(16.5f, 18f); close()
        }
    }
    val Previous: ImageVector by lazy {
        fillIcon("previous") {
            moveTo(19f, 6f); lineTo(9.5f, 12f); lineTo(19f, 18f); close()
            moveTo(5f, 6f); lineTo(7.5f, 6f); lineTo(7.5f, 18f); lineTo(5f, 18f); close()
        }
    }
    val Shuffle: ImageVector by lazy {
        strokeIcon("shuffle") {
            moveTo(4f, 6f); lineTo(7.5f, 6f); curveTo(11f, 6f, 13f, 18f, 16.5f, 18f); lineTo(20f, 18f)
            moveTo(17f, 15f); lineTo(20f, 18f); lineTo(17f, 21f)
            moveTo(4f, 18f); lineTo(7.5f, 18f); curveTo(9.3f, 18f, 10.6f, 15.6f, 11.8f, 12.8f)
            moveTo(13.4f, 9.2f); curveTo(14.4f, 7.2f, 15.3f, 6f, 16.5f, 6f); lineTo(20f, 6f)
            moveTo(17f, 3f); lineTo(20f, 6f); lineTo(17f, 9f)
        }
    }
    val Repeat: ImageVector by lazy {
        strokeIcon("repeat") {
            moveTo(17.5f, 5.5f); lineTo(20.5f, 8.5f); lineTo(17.5f, 11.5f)
            moveTo(20.5f, 8.5f); lineTo(8f, 8.5f); curveTo(5.2f, 8.5f, 3.5f, 10.3f, 3.5f, 13f)
            moveTo(6.5f, 18.5f); lineTo(3.5f, 15.5f); lineTo(6.5f, 12.5f)
            moveTo(3.5f, 15.5f); lineTo(16f, 15.5f); curveTo(18.8f, 15.5f, 20.5f, 13.7f, 20.5f, 11f)
        }
    }
    val RepeatOne: ImageVector by lazy {
        strokeIcon("repeat_one") {
            moveTo(17.5f, 5.5f); lineTo(20.5f, 8.5f); lineTo(17.5f, 11.5f)
            moveTo(20.5f, 8.5f); lineTo(8f, 8.5f); curveTo(5.2f, 8.5f, 3.5f, 10.3f, 3.5f, 13f)
            moveTo(6.5f, 18.5f); lineTo(3.5f, 15.5f); lineTo(6.5f, 12.5f)
            moveTo(3.5f, 15.5f); lineTo(16f, 15.5f); curveTo(18.8f, 15.5f, 20.5f, 13.7f, 20.5f, 11f)
            moveTo(10.8f, 10.2f); lineTo(12f, 9.2f); lineTo(12f, 14.8f)
        }
    }
    val Heart: ImageVector by lazy {
        strokeIcon("heart") {
            moveTo(12f, 20f)
            curveTo(6f, 16f, 3.8f, 12.8f, 3.8f, 9.6f)
            curveTo(3.8f, 6.8f, 5.9f, 4.8f, 8.4f, 4.8f)
            curveTo(10f, 4.8f, 11.3f, 5.6f, 12f, 6.8f)
            curveTo(12.7f, 5.6f, 14f, 4.8f, 15.6f, 4.8f)
            curveTo(18.1f, 4.8f, 20.2f, 6.8f, 20.2f, 9.6f)
            curveTo(20.2f, 12.8f, 18f, 16f, 12f, 20f)
            close()
        }
    }
    val HeartFilled: ImageVector by lazy {
        fillIcon("heart_filled") {
            moveTo(12f, 20.4f)
            curveTo(5.6f, 16.2f, 3.4f, 12.9f, 3.4f, 9.5f)
            curveTo(3.4f, 6.4f, 5.7f, 4.2f, 8.5f, 4.2f)
            curveTo(10.1f, 4.2f, 11.4f, 5.1f, 12f, 6.3f)
            curveTo(12.6f, 5.1f, 13.9f, 4.2f, 15.5f, 4.2f)
            curveTo(18.3f, 4.2f, 20.6f, 6.4f, 20.6f, 9.5f)
            curveTo(20.6f, 12.9f, 18.4f, 16.2f, 12f, 20.4f)
            close()
        }
    }
    val MoreVert: ImageVector by lazy {
        fillIcon("more_vert") {
            circle(12f, 5.5f, 1.7f); circle(12f, 12f, 1.7f); circle(12f, 18.5f, 1.7f)
        }
    }
    val ChevronRight: ImageVector by lazy {
        strokeIcon("chevron_right") { moveTo(9.5f, 5f); lineTo(16.5f, 12f); lineTo(9.5f, 19f) }
    }
    val ChevronLeft: ImageVector by lazy {
        strokeIcon("chevron_left") { moveTo(14.5f, 5f); lineTo(7.5f, 12f); lineTo(14.5f, 19f) }
    }
    val ChevronDown: ImageVector by lazy {
        strokeIcon("chevron_down") { moveTo(5f, 9.5f); lineTo(12f, 16.5f); lineTo(19f, 9.5f) }
    }
    val Close: ImageVector by lazy {
        strokeIcon("close") {
            moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f)
        }
    }
    val Check: ImageVector by lazy {
        strokeIcon("check") { moveTo(4.5f, 12.5f); lineTo(9.5f, 17.5f); lineTo(19.5f, 6.5f) }
    }
    val Plus: ImageVector by lazy {
        strokeIcon("plus") {
            moveTo(12f, 5f); lineTo(12f, 19f); moveTo(5f, 12f); lineTo(19f, 12f)
        }
    }
    val Minus: ImageVector by lazy {
        strokeIcon("minus") { moveTo(5f, 12f); lineTo(19f, 12f) }
    }
    val Queue: ImageVector by lazy {
        strokeIcon("queue") {
            moveTo(4f, 6f); lineTo(20f, 6f)
            moveTo(4f, 11f); lineTo(20f, 11f)
            moveTo(4f, 16f); lineTo(13f, 16f)
            moveTo(16.5f, 14.5f); lineTo(21f, 17.5f); lineTo(16.5f, 20.5f); close()
        }
    }
    val Lyrics: ImageVector by lazy {
        strokeIcon("lyrics") {
            moveTo(5f, 5f); lineTo(15f, 5f)
            moveTo(5f, 10f); lineTo(19f, 10f)
            moveTo(5f, 15f); lineTo(12f, 15f)
            moveTo(5f, 20f); lineTo(16f, 20f)
        }
    }
    val Equalizer: ImageVector by lazy {
        strokeIcon("equalizer") {
            moveTo(6f, 4f); lineTo(6f, 20f); circle(6f, 15f, 2.2f)
            moveTo(12f, 4f); lineTo(12f, 20f); circle(12f, 8f, 2.2f)
            moveTo(18f, 4f); lineTo(18f, 20f); circle(18f, 12.5f, 2.2f)
        }
    }
    val Sleep: ImageVector by lazy {
        strokeIcon("sleep") {
            moveTo(19.5f, 14.5f)
            curveTo(18.2f, 17.8f, 15.2f, 20f, 11.6f, 20f)
            curveTo(6.9f, 20f, 3.8f, 16.4f, 3.8f, 12f)
            curveTo(3.8f, 7.6f, 6.9f, 4f, 11.6f, 4f)
            curveTo(12.7f, 4f, 13.7f, 4.2f, 14.6f, 4.6f)
            curveTo(12.4f, 5.9f, 11f, 8.2f, 11f, 10.9f)
            curveTo(11f, 14.6f, 14f, 17.5f, 17.7f, 17.5f)
            curveTo(18.3f, 17.5f, 18.9f, 17.4f, 19.5f, 17.2f)
            close()
        }
    }
    val Share: ImageVector by lazy {
        strokeIcon("share") {
            moveTo(12f, 15f); lineTo(12f, 4f)
            moveTo(7.5f, 8f); lineTo(12f, 3.5f); lineTo(16.5f, 8f)
            moveTo(5f, 13f); lineTo(5f, 19.5f); curveTo(5f, 20.3f, 5.7f, 21f, 6.5f, 21f)
            lineTo(17.5f, 21f); curveTo(18.3f, 21f, 19f, 20.3f, 19f, 19.5f); lineTo(19f, 13f)
        }
    }
    val Speed: ImageVector by lazy {
        strokeIcon("speed") {
            moveTo(4.5f, 18.5f)
            curveTo(3.4f, 16.4f, 3.5f, 13.9f, 4.8f, 11.7f)
            curveTo(6.4f, 9.1f, 9.1f, 7.5f, 12f, 7.5f)
            curveTo(14.9f, 7.5f, 17.6f, 9.1f, 19.2f, 11.7f)
            curveTo(20.5f, 13.9f, 20.6f, 16.4f, 19.5f, 18.5f)
            moveTo(12f, 15.5f); lineTo(15.8f, 10.2f)
            circle(12f, 15.8f, 1.4f)
        }
    }
    val Album: ImageVector by lazy {
        strokeIcon("album") {
            moveTo(4.5f, 4.5f); lineTo(19.5f, 4.5f); lineTo(19.5f, 19.5f); lineTo(4.5f, 19.5f); close()
            circle(12f, 12f, 3.4f); circle(12f, 12f, 0.6f)
        }
    }
    val Artist: ImageVector by lazy {
        strokeIcon("artist") {
            circle(12f, 8.2f, 3.6f)
            moveTo(4.8f, 20f)
            curveTo(5.6f, 16.4f, 8.6f, 14.6f, 12f, 14.6f)
            curveTo(15.4f, 14.6f, 18.4f, 16.4f, 19.2f, 20f)
        }
    }
    val Folder: ImageVector by lazy {
        strokeIcon("folder") {
            moveTo(3.5f, 6.5f)
            curveTo(3.5f, 5.7f, 4.2f, 5f, 5f, 5f); lineTo(9.6f, 5f); lineTo(12f, 8f)
            lineTo(19f, 8f); curveTo(19.8f, 8f, 20.5f, 8.7f, 20.5f, 9.5f)
            lineTo(20.5f, 18f); curveTo(20.5f, 18.8f, 19.8f, 19.5f, 19f, 19.5f)
            lineTo(5f, 19.5f); curveTo(4.2f, 19.5f, 3.5f, 18.8f, 3.5f, 18f); close()
        }
    }
    val Genre: ImageVector by lazy {
        strokeIcon("genre") {
            moveTo(4f, 4f); lineTo(11f, 4f); lineTo(20f, 13f)
            curveTo(20.6f, 13.6f, 20.6f, 14.5f, 20f, 15.1f)
            lineTo(15.1f, 20f); curveTo(14.5f, 20.6f, 13.6f, 20.6f, 13f, 20f)
            lineTo(4f, 11f); close()
            circle(8f, 8f, 1.4f)
        }
    }
    val Note: ImageVector by lazy {
        strokeIcon("note") {
            moveTo(10f, 18.5f); lineTo(10f, 5.5f)
            curveTo(12.5f, 4.6f, 15.5f, 4.8f, 18f, 6.4f); lineTo(18f, 16.5f)
            circle(7.6f, 18.5f, 2.4f); circle(15.6f, 16.5f, 2.4f)
        }
    }
    val Grid: ImageVector by lazy {
        strokeIcon("grid") {
            moveTo(4.5f, 4.5f); lineTo(10.5f, 4.5f); lineTo(10.5f, 10.5f); lineTo(4.5f, 10.5f); close()
            moveTo(13.5f, 4.5f); lineTo(19.5f, 4.5f); lineTo(19.5f, 10.5f); lineTo(13.5f, 10.5f); close()
            moveTo(4.5f, 13.5f); lineTo(10.5f, 13.5f); lineTo(10.5f, 19.5f); lineTo(4.5f, 19.5f); close()
            moveTo(13.5f, 13.5f); lineTo(19.5f, 13.5f); lineTo(19.5f, 19.5f); lineTo(13.5f, 19.5f); close()
        }
    }
    val ListIcon: ImageVector by lazy {
        strokeIcon("list") {
            moveTo(8.5f, 6f); lineTo(20f, 6f)
            moveTo(8.5f, 12f); lineTo(20f, 12f)
            moveTo(8.5f, 18f); lineTo(20f, 18f)
            circle(4.8f, 6f, 0.9f); circle(4.8f, 12f, 0.9f); circle(4.8f, 18f, 0.9f)
        }
    }
    val Sort: ImageVector by lazy {
        strokeIcon("sort") {
            moveTo(7f, 4f); lineTo(7f, 20f)
            moveTo(3.8f, 16.8f); lineTo(7f, 20f); lineTo(10.2f, 16.8f)
            moveTo(14f, 7f); lineTo(20.5f, 7f)
            moveTo(14f, 12f); lineTo(18.5f, 12f)
            moveTo(14f, 17f); lineTo(16.5f, 17f)
        }
    }
    val Edit: ImageVector by lazy {
        strokeIcon("edit") {
            moveTo(4.5f, 19.5f); lineTo(5.4f, 15.6f); lineTo(16.2f, 4.8f)
            curveTo(16.8f, 4.2f, 17.8f, 4.2f, 18.4f, 4.8f)
            lineTo(19.2f, 5.6f); curveTo(19.8f, 6.2f, 19.8f, 7.2f, 19.2f, 7.8f)
            lineTo(8.4f, 18.6f); close()
            moveTo(14.5f, 6.5f); lineTo(17.5f, 9.5f)
        }
    }
    val Trash: ImageVector by lazy {
        strokeIcon("trash") {
            moveTo(4.5f, 6.5f); lineTo(19.5f, 6.5f)
            moveTo(9.5f, 6.5f); lineTo(9.5f, 4.5f); lineTo(14.5f, 4.5f); lineTo(14.5f, 6.5f)
            moveTo(6.5f, 6.5f); lineTo(7.3f, 19f); curveTo(7.4f, 19.8f, 8f, 20.5f, 8.8f, 20.5f)
            lineTo(15.2f, 20.5f); curveTo(16f, 20.5f, 16.6f, 19.8f, 16.7f, 19f); lineTo(17.5f, 6.5f)
            moveTo(10f, 10.5f); lineTo(10.3f, 16.5f)
            moveTo(14f, 10.5f); lineTo(13.7f, 16.5f)
        }
    }
    val Info: ImageVector by lazy {
        strokeIcon("info") {
            circle(12f, 12f, 8.5f)
            moveTo(12f, 11f); lineTo(12f, 16f)
            circle(12f, 7.8f, 0.8f)
        }
    }
    val History: ImageVector by lazy {
        strokeIcon("history") {
            moveTo(4.2f, 12f)
            curveTo(4.2f, 7.7f, 7.7f, 4.2f, 12f, 4.2f)
            curveTo(16.3f, 4.2f, 19.8f, 7.7f, 19.8f, 12f)
            curveTo(19.8f, 16.3f, 16.3f, 19.8f, 12f, 19.8f)
            curveTo(9.9f, 19.8f, 8f, 18.9f, 6.7f, 17.4f)
            moveTo(4f, 20f); lineTo(4.4f, 15.8f); lineTo(8.4f, 16.6f)
            moveTo(12f, 8f); lineTo(12f, 12.4f); lineTo(15.2f, 14f)
        }
    }
    val Trending: ImageVector by lazy {
        strokeIcon("trending") {
            moveTo(4f, 16.5f); lineTo(9f, 11f); lineTo(13f, 14f); lineTo(19.5f, 7f)
            moveTo(14.8f, 6.8f); lineTo(19.7f, 6.8f); lineTo(19.7f, 11.7f)
        }
    }
    val Sparkle: ImageVector by lazy {
        strokeIcon("sparkle") {
            moveTo(12f, 4f)
            curveTo(12.7f, 8.2f, 14.2f, 10.4f, 18.5f, 12f)
            curveTo(14.2f, 13.6f, 12.7f, 15.8f, 12f, 20f)
            curveTo(11.3f, 15.8f, 9.8f, 13.6f, 5.5f, 12f)
            curveTo(9.8f, 10.4f, 11.3f, 8.2f, 12f, 4f)
            close()
        }
    }
    val ArrowUp: ImageVector by lazy {
        strokeIcon("arrow_up") {
            moveTo(12f, 19.5f); lineTo(12f, 5f)
            moveTo(6f, 10.5f); lineTo(12f, 4.5f); lineTo(18f, 10.5f)
        }
    }
    val ArrowDown: ImageVector by lazy {
        strokeIcon("arrow_down") {
            moveTo(12f, 4.5f); lineTo(12f, 19f)
            moveTo(6f, 13.5f); lineTo(12f, 19.5f); lineTo(18f, 13.5f)
        }
    }
    val Drag: ImageVector by lazy {
        fillIcon("drag") {
            circle(9f, 6f, 1.5f); circle(15f, 6f, 1.5f)
            circle(9f, 12f, 1.5f); circle(15f, 12f, 1.5f)
            circle(9f, 18f, 1.5f); circle(15f, 18f, 1.5f)
        }
    }
    val Copy: ImageVector by lazy {
        strokeIcon("copy") {
            moveTo(9f, 9f); lineTo(19f, 9f); lineTo(19f, 19f); lineTo(9f, 19f); close()
            moveTo(15f, 9f); lineTo(15f, 5.5f); curveTo(15f, 4.7f, 14.3f, 4f, 13.5f, 4f)
            lineTo(5.5f, 4f); curveTo(4.7f, 4f, 4f, 4.7f, 4f, 5.5f)
            lineTo(4f, 13.5f); curveTo(4f, 14.3f, 4.7f, 15f, 5.5f, 15f); lineTo(9f, 15f)
        }
    }
    val Crystal: ImageVector by lazy {
        strokeIcon("crystal") {
            moveTo(12f, 3f); lineTo(18.5f, 9f); lineTo(15f, 21f); lineTo(9f, 21f); lineTo(5.5f, 9f); close()
            moveTo(5.5f, 9f); lineTo(18.5f, 9f)
            moveTo(12f, 3f); lineTo(9f, 9f); lineTo(12f, 21f); lineTo(15f, 9f)
        }
    }
    val Mic: ImageVector by lazy {
        strokeIcon("mic") {
            moveTo(9f, 4.5f); lineTo(15f, 4.5f); lineTo(15f, 12f)
            curveTo(15f, 14.2f, 13.7f, 15.5f, 12f, 15.5f)
            curveTo(10.3f, 15.5f, 9f, 14.2f, 9f, 12f); close()
            moveTo(5.5f, 11f); curveTo(5.5f, 15.5f, 8.4f, 18.5f, 12f, 18.5f)
            curveTo(15.6f, 18.5f, 18.5f, 15.5f, 18.5f, 11f)
            moveTo(12f, 18.5f); lineTo(12f, 21.5f)
            moveTo(8.5f, 21.5f); lineTo(15.5f, 21.5f)
        }
    }
    val Speaker: ImageVector by lazy {
        strokeIcon("speaker") {
            moveTo(4f, 9.5f); lineTo(8f, 9.5f); lineTo(14f, 5f); lineTo(14f, 19f)
            lineTo(8f, 14.5f); lineTo(4f, 14.5f); close()
            moveTo(17f, 9.5f); curveTo(18.3f, 11f, 18.3f, 13f, 17f, 14.5f)
            moveTo(19.4f, 7.2f); curveTo(21.6f, 9.8f, 21.6f, 14.2f, 19.4f, 16.8f)
        }
    }
}
