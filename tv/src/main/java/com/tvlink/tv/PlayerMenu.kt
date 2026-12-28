package com.tvlink.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/** A list at the right side of the video, used with the TV's own remote: subtitles, sound and what plays next. */
class PlayerMenu(c: Context) : LinearLayout(c) {
    /** One line. [on] puts a tick before it; a line without [run] only tells something. */
    class Row(val text: String, val small: String = "", val on: Boolean = false, val run: (() -> Unit)? = null)

    private val head = TextView(c)
    private val list = ListView(c)
    private var rows: List<Row> = emptyList()
    private var back: (() -> Unit)? = null
    var onClose: () -> Unit = {}
    val open get() = visibility == View.VISIBLE

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int) = rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun isEnabled(i: Int) = rows[i].run != null
        override fun areAllItemsEnabled() = false
        override fun getView(i: Int, v: View?, p: ViewGroup): View {
            val box = v as? LinearLayout ?: LinearLayout(context).apply {
                orientation = VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10))
                addView(TextView(context).apply { textSize = 19f; setTextColor(Color.WHITE); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                addView(TextView(context).apply { textSize = 14f; setTextColor(Ui.DIM); maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
            }
            val r = rows[i]
            (box.getChildAt(0) as TextView).apply { text = if (r.on) "✓  ${r.text}" else r.text; setTextColor(if (r.on) Ui.ACCENT else Color.WHITE); visibility = if (r.text.isEmpty()) View.GONE else View.VISIBLE }
            (box.getChildAt(1) as TextView).apply { text = r.small; visibility = if (r.small.isEmpty()) View.GONE else View.VISIBLE }
            return box
        }
    }

    init {
        orientation = VERTICAL; visibility = View.GONE
        setPadding(dp(16), dp(28), dp(16), dp(20)); setBackgroundColor(0xF50C181A.toInt())
        head.apply { textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; setPadding(dp(16), 0, dp(16), dp(12)); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        addView(head, LayoutParams(-1, -2))
        list.apply { adapter = this@PlayerMenu.adapter; divider = null; selector = Ui.selector(context); setDrawSelectorOnTop(false); isVerticalScrollBarEnabled = false; itemsCanFocus = false
            setOnItemClickListener { _, _, i, _ -> rows.getOrNull(i)?.run?.invoke() } }
        addView(list, LayoutParams(-1, 0, 1f))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Shows a list. [back] is where Back and the left arrow lead; without it they close the menu. */
    fun show(title: String, l: List<Row>, at: Int = -1, back: (() -> Unit)? = null) {
        val same = open && head.text.toString() == title
        val was = list.selectedItemPosition
        head.text = title; rows = l; this.back = back
        adapter.notifyDataSetChanged()
        visibility = View.VISIBLE
        list.requestFocusFromTouch(); list.requestFocus()
        val first = l.indexOfFirst { it.run != null }.coerceAtLeast(0)
        val to = when { at >= 0 -> at; same && was in l.indices && l[was].run != null -> was; else -> l.indexOfFirst { it.on && it.run != null }.takeIf { it >= 0 } ?: first }
        list.setSelection(to)
    }

    fun close() { if (!open) return; visibility = View.GONE; rows = emptyList(); adapter.notifyDataSetChanged(); onClose() }

    /** Keys while the menu is open. True when used here; the list itself takes up, down and OK. */
    fun key(e: KeyEvent): Boolean {
        val leave = e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_ESCAPE
        if (leave || e.keyCode == KeyEvent.KEYCODE_MENU || e.keyCode == KeyEvent.KEYCODE_CAPTIONS) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) { val b = back; if (leave && b != null) b() else close() }
            return true
        }
        return e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
    }
}

/** Colours and shapes the TV's own screens share. */
object Ui {
    val ACCENT = Color.rgb(94, 200, 168)
    val DIM = Color.rgb(160, 180, 180)
    val BACK = Color.rgb(12, 24, 26)
    val CARD = Color.rgb(24, 46, 50)
    val FOCUS = Color.rgb(28, 120, 108)
    fun round(c: Context, color: Int, r: Int = 10) = GradientDrawable().apply { cornerRadius = r * c.resources.displayMetrics.density; setColor(color) }
    /** The chosen line of a list: bright while the list has the remote, faint while it does not. */
    fun selector(c: Context) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_window_focused, android.R.attr.state_focused), round(c, FOCUS))
        addState(intArrayOf(android.R.attr.state_pressed), round(c, FOCUS))
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    }
}
