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
 * The bars and fixed headers get out of the way while a list is read downwards, and come back
 * with the first pull the other way: they follow the finger, then settle fully in or fully out.
 * The now-playing bars are not among them.
 */
class Bars(private val span: Float) {
    /** How far they have gone: 0 all shown, [span] all hidden. */
    private var off by mutableFloatStateOf(0f)
    /** 0 all shown, 1 all hidden. Read it while laying out, so moving them redraws without recomposing. */
    val hidden get() = off / span
    private var down = false
    private var moves = 0

    fun show() { moves++; off = 0f }

    val scroll = object : NestedScrollConnection {
        // Pulling back towards the top brings them at once, even where the list cannot move further.
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y > 0 && off > 0f) { moves++; down = false; off = (off - available.y).coerceAtLeast(0f) }
            return Offset.Zero
        }
        // Going down hides them only as far as the list really moves: a short list keeps them.
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y < 0 && off < span) { moves++; down = true; off = (off - consumed.y).coerceAtMost(span) }
            return Offset.Zero
        }
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity { settle(); return Velocity.Zero }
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
