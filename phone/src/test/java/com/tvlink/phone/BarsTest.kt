package com.tvlink.phone

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BarsTest {
    private val clock = BroadcastFrameClock(); private var now = 0L
    private val bars = Bars(CoroutineScope(Dispatchers.Unconfined + clock), pull = 100f, push = 24f)
    private inner class List(val end: Float) : Reel {
        var at = 0f
        override val atTop get() = at <= 0f
        override val more get() = at < end
        override val depth get() = at.toInt()
        override fun shift(d: Float) { at = (at + d).coerceIn(0f, end) }
    }
    private fun frame() { now += 16_000_000; clock.sendFrame(now) }
    /** Where the first row is on the screen. */
    private fun List.row() = (150 - bars.cut(0, 64) - bars.cut(1, 86)) - at
    private fun List.drag(y: Float) {
        val pre = bars.scroll.onPreScroll(Offset(0f, y), NestedScrollSource.UserInput).y
        val was = at; at = (at - (y - pre)).coerceIn(0f, end); val used = was - at
        bars.scroll.onPostScroll(Offset(0f, used), Offset(0f, y - pre - used), NestedScrollSource.UserInput)
    }
    private fun up() = runBlocking { bars.scroll.onPostFling(Velocity.Zero, Velocity.Zero); Unit }
    private fun start(end: Float) = List(end).also { bars.height(0, 64); bars.height(1, 86); bars.enter(it) }

    @Test fun theListMovesOnlyWithTheFinger() {
        val l = start(5000f); var finger = 0f; val zero = l.row()
        fun go(step: Float, times: Int) = repeat(times) { l.drag(step); finger += step; frame(); assertEquals("after $finger", zero + finger, l.row(), 0.51f) }
        go(-7f, 100); assertEquals(1f, bars.hidden)          // headers first, then the list, at the finger's speed
        go(9f, 5); assertEquals(1f, bars.hidden)             // a small move back changes nothing
        go(9f, 30); assertEquals(0f, bars.hidden)            // a clear pull brings them, over a list that stands still
        go(-7f, 60); assertEquals(1f, bars.hidden)
        go(5f, 161); assertEquals(0f, bars.hidden); assertTrue(l.atTop)
    }

    @Test fun theyGlideOnAfterTheFingerIsGone() {
        val l = start(5000f); repeat(200) { l.drag(-10f) }; up(); assertEquals(1f, bars.hidden)
        repeat(12) { l.drag(10f) }; up(); val row = l.row()
        repeat(20) { frame(); assertEquals(row, l.row(), 0.51f) }
        assertEquals(0f, bars.hidden)
    }

    @Test fun halfWaySettlesAndShortListsKeepTheirBars() {
        val l = start(5000f); repeat(6) { l.drag(-10f) }; up(); repeat(20) { frame() }; assertEquals(0f, bars.hidden)
        repeat(10) { l.drag(-10f) }; up(); repeat(20) { frame() }; assertEquals(1f, bars.hidden)
        val s = start(0f); repeat(20) { s.drag(-10f) }; assertEquals(0f, bars.hidden)
    }

    @Test fun choosingHoldsThem() {
        val l = start(5000f); repeat(100) { l.drag(-10f) }; bars.hold(true); repeat(20) { frame() }; assertEquals(0f, bars.hidden)
        repeat(50) { l.drag(-10f); frame() }; assertEquals(0f, bars.hidden)
        bars.hold(false); repeat(50) { l.drag(-10f); frame() }; assertEquals(1f, bars.hidden)
    }
}
