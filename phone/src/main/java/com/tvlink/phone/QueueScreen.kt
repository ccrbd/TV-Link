package com.tvlink.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

@Composable
fun QueueScreen(toVideos: () -> Unit) {
    val queue by Tv.queue.collectAsState(); val player by Tv.player.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    var sure by remember { mutableStateOf(false) }
    if (queue.items.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("The queue is empty", style = MaterialTheme.typography.titleMedium)
            Text("Videos you add play one after the other.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(toVideos, Modifier.padding(top = 16.dp)) { Text("Add videos") }
        }
        return
    }
    // While a row is dragged, its new place is shown here first and sent to the TV when it is dropped.
    var order by remember { mutableStateOf(queue.items) }
    // Who added a video matters only when more than one phone or computer did.
    val many = queue.items.map { it.dev }.filter { it.isNotEmpty() }.distinct().size > 1
    var held by remember { mutableStateOf<String?>(null) }
    var shift by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(queue, held) { if (held == null) order = queue.items }
    val list = rememberLazyListState()
    // Played videos fold away, so what plays now and next is at the top.
    var showPlayed by rememberSaveable { mutableStateOf(false) }
    // Removed rows hide at once and leave the TV only when Undo was not pressed.
    var gone by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(Unit) { if (showPlayed && queue.index > 1) list.scrollToItem(queue.index - 1) }
    val edge = with(LocalDensity.current) { 72.dp.toPx() }

    fun settle() {
        val id = held ?: return
        val info = list.layoutInfo.visibleItemsInfo
        val me = info.find { it.key == id } ?: return
        val mid = me.offset + shift + me.size / 2
        val over = info.find { it.key != id && mid.toInt() in it.offset..(it.offset + it.size) } ?: return
        val from = order.indexOfFirst { it.id == id }; val to = order.indexOfFirst { it.id == over.key }
        if (from < 0 || to < 0) return
        // Swap only once the middle has passed the other row's middle, or rows of different height would flicker.
        val other = over.offset + over.size / 2
        if (if (to > from) mid < other else mid > other) return
        if (from == list.firstVisibleItemIndex || to == list.firstVisibleItemIndex) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        order = order.toMutableList().apply { add(to, removeAt(from)) }
        shift += if (to > from) -(over.size).toFloat() else over.size.toFloat()
    }
    LaunchedEffect(held) {
        while (held != null) {
            val me = list.layoutInfo.visibleItemsInfo.find { it.key == held }
            if (me != null) {
                val top = me.offset + shift; val bottom = top + me.size
                val by = if (top < edge / 2) -14f else if (bottom > list.layoutInfo.viewportEndOffset - edge / 2) 14f else 0f
                if (by != 0f) { shift += list.scrollBy(by); settle() }
            }
            delay(16)
        }
    }

    Column {
        Row(Modifier.hideUp(1).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchField(q, "Search the queue", Modifier.weight(1f)) { q = it }
            TextButton({ sure = true }) { Text("Clear") }
        }
        val now = order.indexOfFirst { it.id == queue.cur }
        val playedIds = if (now > 0) order.take(now).map { it.id }.filter { it !in gone } else emptyList()
        val shown = (if (q.isBlank()) order.filter { showPlayed || it.id !in playedIds } else order.filter { matches(q, it.title) }).filter { it.id !in gone }
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp), list, contentPadding = PaddingValues(bottom = 16.dp)) {
                if (q.isBlank() && playedIds.isNotEmpty()) item("played") {
                    Row(Modifier.fillMaxWidth().clickable { showPlayed = !showPlayed }.padding(start = 16.dp, end = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (showPlayed) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Played (${playedIds.size})", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton({ val ids = playedIds; gone = gone + ids
                            Tv.notes.tryEmit(Tv.Note("${ids.size} played videos removed", "Undo", { gone = gone - ids.toSet() }, { Tv.remove(ids) })) }) { Text("Clear played") }
                    }
                }
                if (shown.isEmpty() && (playedIds.isEmpty() || q.isNotBlank())) item("none") { Text("Nothing found", Modifier.padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(shown, { it.id }) { i ->
                    val cur = i.id == queue.cur; val mine = held == i.id
                    val played = now >= 0 && order.indexOf(i) < now
                    Row((if (mine) Modifier.zIndex(1f).graphicsLayer { translationY = shift; shadowElevation = 12f } else Modifier.animateItem())
                        .fillMaxWidth().background(if (mine) MaterialTheme.colorScheme.surfaceContainerHighest else if (cur) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background)
                        .clickable { Tv.jumpTo(i) }.heightIn(min = 64.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (q.isBlank()) Icon(Icons.Rounded.DragHandle, "Move ${i.title}", Modifier.pointerInput(i.id) {
                            detectDragGestures(
                                onDragStart = { held = i.id; shift = 0f },
                                onDrag = { e, d -> e.consume(); shift += d.y; settle() },
                                onDragCancel = { held = null; shift = 0f },
                                onDragEnd = {
                                    val at = order.indexOfFirst { it.id == i.id }
                                    if (at >= 0 && at != Tv.queue.value.items.indexOfFirst { it.id == i.id }) {
                                        Tv.move(i.id, order.getOrNull(at + 1)?.id.orEmpty())
                                        Tv.queue.value = Tv.queue.value.copy(items = order) // until the TV answers
                                    }
                                    held = null; shift = 0f
                                },
                            )
                        }.padding(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) else Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f).padding(vertical = 8.dp).alpha(if (played) 0.7f else 1f)) {
                            Text(i.title, fontWeight = if (cur) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val sub = listOfNotNull(if (cur && player.on) "Now playing" else if (cur) "Stopped here" else if (played) "Played" else null, if (i.ms > 0) clock(i.ms) else null, if (i.dev.isEmpty()) "Link" else if (i.dev != Tv.me && many) i.from else null)
                            if (sub.isNotEmpty()) Text(sub.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (cur && player.on) Icon(Icons.Rounded.GraphicEq, null, Modifier.padding(8.dp), tint = MaterialTheme.colorScheme.primary)
                        else if (!cur) Box {
                            var menu by remember { mutableStateOf(false) }
                            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Options for ${i.title}") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Play now") }, { menu = false; Tv.jumpTo(i) })
                                if (now >= 0) DropdownMenuItem({ Text("Play next") }, { menu = false; order.drop(now + 1).firstOrNull { it.id != i.id }.let { Tv.move(i.id, it?.id.orEmpty()) } })
                            }
                        }
                        IconButton({ gone = gone + i.id; Tv.notes.tryEmit(Tv.Note("Removed ${i.title}", "Undo", { gone = gone - i.id }, { Tv.remove(listOf(i.id)) })) }) { Icon(Icons.Rounded.Close, "Remove ${i.title}") }
                    }
                }
            }
            ScrollBar(list)
        }
    }
    if (sure) AlertDialog({ sure = false }, title = { Text("Clear the queue?") }, text = { Text("The video that is playing goes on. Nothing is deleted from your phone.") },
        confirmButton = { TextButton({ sure = false; Tv.clear() }) { Text("Clear") } }, dismissButton = { TextButton({ sure = false }) { Text("Cancel") } })
}
