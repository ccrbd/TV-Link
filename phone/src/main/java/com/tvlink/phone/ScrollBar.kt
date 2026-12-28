package com.tvlink.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A handle on the right edge of a long list: shows how far down it is, and drags straight to any place in it. */
@Composable
fun BoxScope.ScrollBar(state: LazyListState) {
    Follow(state)
    val info = state.layoutInfo
    Bar(info.totalItemsCount, info.visibleItemsInfo.size, state.firstVisibleItemIndex) { state.scrollToItem(it) }
}

@Composable
fun BoxScope.ScrollBar(state: LazyGridState) {
    Follow(state)
    val info = state.layoutInfo
    Bar(info.totalItemsCount, info.visibleItemsInfo.size, state.firstVisibleItemIndex) { state.scrollToItem(it) }
}

@Composable
private fun BoxScope.Bar(total: Int, visible: Int, first: Int, jump: suspend (Int) -> Unit) {
    var h by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val d = LocalDensity.current
    // Only for lists longer than about two screens.
    if (total <= 0 || visible <= 0 || total < visible * 2) return
    val room = (total - visible).coerceAtLeast(1)
    val frac = if (dragging) dragFrac else (first.toFloat() / room).coerceIn(0f, 1f)
    val thumbPx = with(d) { 52.dp.roundToPx() }
    val y = ((h - thumbPx).coerceAtLeast(0) * frac).roundToInt()
    Box(Modifier.align(Alignment.TopEnd).fillMaxHeight().width(1.dp).onSizeChanged { h = it.height })
    Row(Modifier.align(Alignment.TopEnd).offset { IntOffset(0, y) }, verticalAlignment = Alignment.CenterVertically) {
        if (dragging) Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.inverseSurface, modifier = Modifier.padding(end = 6.dp)) {
            Text("${(frac * room).roundToInt() + 1} of $total", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge)
        }
        // The touch area is wider than the handle that shows.
        Box(Modifier.width(28.dp).height(52.dp).semantics { contentDescription = "Scroll the list" }
            .pointerInput(total, visible, h) {
                var startY = 0f; var moved = 0f
                detectVerticalDragGestures(
                    onDragStart = { startY = y.toFloat(); moved = 0f; dragFrac = frac; dragging = true },
                    onDragEnd = { dragging = false }, onDragCancel = { dragging = false },
                ) { ch, dy ->
                    ch.consume(); moved += dy
                    val f = ((startY + moved) / (h - thumbPx).coerceAtLeast(1)).coerceIn(0f, 1f)
                    dragFrac = f
                    scope.launch { jump((f * room).roundToInt()) }
                }
            }) {
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 3.dp).width(if (dragging) 8.dp else 5.dp).height(52.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = if (dragging) 1f else 0.7f), RoundedCornerShape(50)))
        }
    }
}
