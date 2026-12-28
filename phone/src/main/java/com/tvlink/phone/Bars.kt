package com.tvlink.phone

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The list on the screen, as far as the bars need to know it. */
interface Reel {
    val atTop: Boolean
    val more: Boolean
    /** How far below its start it is, in pixels; any large number once the first row is out of sight. */
    val depth: Int
    /** Moves it by [d] pixels, onwards when positive, without anyone's finger. */
    fun shift(d: Float)
}

/**
 * The bars and fixed headers get out of the way while a list is read downwards. What is read moves only with the
 * finger, never because a bar moves:
 * - at the start of a list the headers leave and come back with the finger, as if they were its first rows;
 * - further down they glide out after a short way on ([push]) and in after a clear pull back ([pull]), over a list
 *   that stands still: it is moved the other way by just as much as the headers make room.
 * The now-playing bars are not among them.
 */
class Bars(private val scope: CoroutineScope, private val pull: Float, private val push: Float) {
    /** The headers from top to bottom: their place in the order, and their full height. */
    private val heights = mutableStateMapOf<Int, Int>()
    private val span get() = heights.values.sum()
    /** How much of the headers is out of sight, in pixels. */
    private var off by mutableFloatStateOf(0f)
    private val px get() = off.roundToInt().coerceIn(0, span)
    /** 0 all shown, 1 all hidden. Read while laying out, so moving them redraws without recomposing. */
    val hidden get() = span.let { if (it == 0) 0f else px / it.toFloat() }

    private var list: Reel? = null
    private var held = false
    private var glide: Job? = null
    private var goal = 0
    /** How far the list has gone back up, and down, less what it went the other way since. */
    private var back = 0f
    private var ahead = 0f

    fun height(rank: Int, h: Int) { if (heights[rank] != h) heights[rank] = h }
    fun gone(rank: Int) { heights.remove(rank) }
    /** How much of this header is out of sight: they leave as one block, the topmost first. */
    fun cut(rank: Int, h: Int) = (px - heights.entries.sumOf { if (it.key < rank) it.value else 0 }).coerceIn(0, h)

    fun show() { glide?.cancel(); glide = null; off = 0f; back = 0f; ahead = 0f }
    /** Another list is on the screen: it starts with everything in sight. */
    fun enter(l: Reel) { list = l; show() }
    fun leave(l: Reel) { if (list === l) { list = null; show() } }
    /** While something is being chosen the bars stay. */
    fun hold(v: Boolean) { held = v; if (v) glideTo(0) }

    val scroll = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val l = list ?: return Offset.Zero
            val y = available.y
            if (held || y == 0f || !l.atTop) return Offset.Zero
            val to = when {
                y < 0 && off < span && (off > 0f || l.more) -> (off - y).coerceAtMost(span.toFloat()) // a list that fits keeps its bars
                y > 0 && off > 0f -> (off - y).coerceAtLeast(0f)
                else -> return Offset.Zero
            }
            glide?.cancel(); glide = null
            val used = off - to; off = to
            return Offset(0f, used)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            val l = list ?: return Offset.Zero
            val y = consumed.y
            if (y > 0) { back += y; ahead = (ahead - y).coerceAtLeast(0f) } else if (y < 0) { ahead -= y; back = (back + y).coerceAtLeast(0f) }
            if (held || l.atTop) return Offset.Zero
            if (y > 0 && back > pull) glideTo(0) else if (y < 0 && ahead > push && l.depth >= span) glideTo(span)
            return Offset.Zero
        }

        // Each pull counts by itself: several small ones do not add up. Half way is no place to stop.
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            back = 0f; ahead = 0f
            if (glide == null && off > 0f && off < span) glideTo(if (off < span / 2f) 0 else span)
            return Velocity.Zero
        }
    }

    private fun glideTo(to: Int) {
        if (glide != null && goal == to || glide == null && px == to) return
        glide?.cancel(); goal = to
        val still = list?.takeIf { !it.atTop } // at its start the list goes along with the headers
        val from = px
        glide = scope.launch {
            val start = withFrameNanos { it }
            while (true) {
                val t = ((withFrameNanos { it } - start) / 220_000_000f).coerceIn(0f, 1f)
                val was = px
                off = (from + (to - from) * FastOutSlowInEasing.transform(t)).roundToInt().toFloat()
                still?.shift((was - px).toFloat())
                if (t >= 1f) break
            }
            glide = null
        }
    }
}

val LocalBars = staticCompositionLocalOf<Bars?> { null }

/** The bars go by this list while it is on the screen. */
@Composable
fun Follow(s: LazyListState) = Follow(s, object : Reel {
    override val atTop get() = !s.canScrollBackward
    override val more get() = s.canScrollForward
    override val depth get() = if (s.firstVisibleItemIndex > 0) Int.MAX_VALUE else s.firstVisibleItemScrollOffset
    override fun shift(d: Float) { s.dispatchRawDelta(d) }
})
@Composable
fun Follow(s: LazyGridState) = Follow(s, object : Reel {
    override val atTop get() = !s.canScrollBackward
    override val more get() = s.canScrollForward
    override val depth get() = if (s.firstVisibleItemIndex > 0) Int.MAX_VALUE else s.firstVisibleItemScrollOffset
    override fun shift(d: Float) { s.dispatchRawDelta(d) }
})
@Composable
private fun Follow(key: Any, l: Reel) {
    val bars = LocalBars.current ?: return
    DisposableEffect(key, bars) { bars.enter(l); onDispose { bars.leave(l) } }
}

/** Slides up out of sight as the list goes down. [rank] is its place from the top: the top bar is 0. It does not go while [stay]. */
fun Modifier.hideUp(rank: Int, stay: Boolean = false) = composed {
    val bars = LocalBars.current ?: return@composed this
    DisposableEffect(rank, bars) { onDispose { bars.gone(rank) } }
    LaunchedEffect(stay, bars) { if (stay) bars.hold(true) }
    if (stay) DisposableEffect(bars) { onDispose { bars.hold(false) } }
    clipToBounds().layout { m, c ->
        val p = m.measure(c)
        bars.height(rank, p.height)
        val cut = bars.cut(rank, p.height)
        layout(p.width, p.height - cut) { p.placeRelative(0, -cut) }
    }
}

/** Slides down out of sight: the tabs along the bottom. */
fun Modifier.hideDown() = composed {
    val bars = LocalBars.current ?: return@composed this
    clipToBounds().layout { m, c ->
        val p = m.measure(c)
        layout(p.width, (p.height * (1 - bars.hidden)).roundToInt().coerceIn(0, p.height)) { p.placeRelative(0, 0) }
    }
}
