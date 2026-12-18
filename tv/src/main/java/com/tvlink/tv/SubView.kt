package com.tvlink.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Html
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.view.View

/** Draws subtitle lines at the bottom of the screen, with an outline or a dark box. */
class SubView(c: Context) : View(c) {
    private val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val edge = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; color = Color.BLACK }
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB0000000.toInt() }
    private var raw = ""
    private var text: CharSequence = ""
    private var front: StaticLayout? = null
    private var behind: StaticLayout? = null
    private var box = false
    private var margin = 0
    private val r = RectF()
    /** Room to leave at the bottom, above what [margin] asks for, while the progress bar shows. */
    var lift = 0
        set(v) { if (field != v) { field = v; invalidate() } }

    fun style(size: Float, color: Int, face: Typeface, outline: Float, box: Boolean, margin: Int) {
        fill.textSize = size; fill.color = color; fill.typeface = face
        edge.textSize = size; edge.typeface = face; edge.strokeWidth = outline
        this.box = box; this.margin = margin
        build()
    }

    fun show(s: String) {
        if (s == raw) return
        raw = s
        text = if (s.isEmpty()) "" else if (s.contains('<') || s.contains('&')) Html.fromHtml(s.replace("\n", "<br>"), Html.FROM_HTML_MODE_LEGACY) else s
        build()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { build() }

    private fun build() {
        val w = (width * 0.9f).toInt()
        if (text.isEmpty() || w <= 0) { front = null; behind = null; invalidate(); return }
        front = StaticLayout.Builder.obtain(text, 0, text.length, fill, w).setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
        // The outline is drawn in black under the letters, whatever colour a line asks for.
        behind = if (edge.strokeWidth > 0 && !box) {
            val plain = SpannableString(text).apply { getSpans(0, length, ForegroundColorSpan::class.java).forEach { removeSpan(it) } }
            StaticLayout.Builder.obtain(plain, 0, plain.length, edge, w).setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
        } else null
        invalidate()
    }

    override fun onDraw(cv: Canvas) {
        val f = front ?: return
        val x = (width - f.width) / 2f
        val y = height - maxOf(margin, lift) - f.height.toFloat()
        cv.save(); cv.translate(x, y)
        if (box) {
            val pad = fill.textSize * 0.25f
            for (l in 0 until f.lineCount) {
                if (f.getLineEnd(l) - f.getLineStart(l) <= 0) continue
                r.set(f.getLineLeft(l) - pad, f.getLineTop(l).toFloat(), f.getLineRight(l) + pad, f.getLineBottom(l).toFloat())
                cv.drawRoundRect(r, pad / 2, pad / 2, back)
            }
        }
        behind?.draw(cv)
        f.draw(cv)
        cv.restore()
    }
}
