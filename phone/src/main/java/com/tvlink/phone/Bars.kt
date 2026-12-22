package com.tvlink.phone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Velocity
import kotlin.math.roundToInt

/**
 * The bars and fixed headers get out of the way while a list is read downwards, and come back with a
 * clear pull the other way ([pull] far), or at the top of the list. A small move back, as happens in
 * ordinary reading, changes nothing. They follow the finger, then settle fully in or fully out.
 * The now-playing bars are not among them.
 */
class Bars(private val span: Float, private val pull: Float, private val push: Float) {
    /** How far they have gone: 0 all shown, [span] all hidden. */
    private var off by mutableFloatStateOf(0f)
    /** 0 all shown, 1 all hidden. Read it while laying out, so moving them redraws without recomposing. */
    val hidden get() = off / span
    private var down = false
    private var moves = 0
    /** How far the list has gone back up, and down, less what it went the other way since. */
    private var back = 0f
    private var ahead = 0f
    /** How far below its start the list is; back at the start the bars always come, however short the way was. */
    private var depth = 0f

    fun show() { moves++; off = 0f; back = 0f; ahead = 0f; depth = 0f }

    val scroll = object : NestedScrollConnection {
        // Only what the list really moves counts, so a short list keeps its bars; at its top they always come.
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            val y = consumed.y
            depth = (depth - y).coerceAtLeast(0f)
            if (y > 0) { back += y; ahead = (ahead - y).coerceAtLeast(0f) } else if (y < 0) { ahead -= y; back = (back + y).coerceAtLeast(0f) }
            if (available.y > 0 && off > 0f) { moves++; down = false; off = (off - available.y).coerceAtLeast(0f) }
            else if (y > 0 && off > 0f && (back > pull || depth == 0f)) { moves++; down = false; off = (off - y).coerceAtLeast(0f) }
            else if (y < 0 && off < span && ahead > push) { moves++; down = true; off = (off - y).coerceAtMost(span) }
            return Offset.Zero
        }
        // Each pull counts by itself: several small ones do not add up.
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity { back = 0f; ahead = 0f; settle(); return Velocity.Zero }
    }

    /** Half way is no place to stop: finish the way the finger was going. */
    private suspend fun settle() {
        if (off <= 0f || off >= span) return
        val me = ++moves; val from = off; val to = if (down) span else 0f
        val start = withFrameNanos { it }
        while (true) {
            val t = ((withFrameNanos { it } - start) / 180_000_000f).coerceAtMost(1f)
            if (moves != me) return // a finger took over
            off = from + (to - from) * (1 - (1 - t) * (1 - t))
            if (t >= 1f) return
        }
    }
}

val LocalBars = staticCompositionLocalOf<Bars?> { null }

/** Slides up out of sight as the list goes down: the top bar and the search and filters under it. */
fun Modifier.hideUp(on: Boolean = true) = slide(on, up = true)
/** Slides down out of sight: the tabs along the bottom. */
fun Modifier.hideDown(on: Boolean = true) = slide(on, up = false)

private fun Modifier.slide(on: Boolean, up: Boolean) = if (!on) this else composed {
    val bars = LocalBars.current ?: return@composed this
    clipToBounds().layout { m, c ->
        val p = m.measure(c)
        val h = (p.height * (1 - bars.hidden)).roundToInt().coerceIn(0, p.height)
        layout(p.width, h) { p.placeRelative(0, if (up) h - p.height else 0) }
    }
}
