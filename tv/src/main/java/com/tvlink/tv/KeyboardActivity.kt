package com.tvlink.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView

/**
 * Selects our keyboard again after the TV has deselected it, which this TV does now and then.
 * No app may select a keyboard itself, but Android has a small window for it that any app can open, and the TV's touch
 * helper can press in it. The TV's own settings page is not used: "System Recovery" is right below the keyboard there.
 *
 * Presses only while that window is in front of this screen, which then covers everything else, so a press that
 * misses closes the window or selects another keyboard, and is tried again a little higher or lower.
 */
class KeyboardActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var words: TextView
    private var front = false
    private var done = false
    private var started = false
    private var n = 0
    private var ys = listOf<Double>()
    private val imm get() = getSystemService(InputMethodManager::class.java)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        LinkService.start(this)
        words = TextView(this).apply {
            text = "Turning on the phone's arrows…"; textSize = 24f; setTextColor(Color.WHITE); setBackgroundColor(Color.argb(235, 12, 24, 26))
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; val p = (48 * resources.displayMetrics.density).toInt(); setPadding(p, p, p, p)
        }
        setContentView(words)
        closeWindows()
    }

    /** Closes Android's keyboard window, also one left open earlier, which would keep this screen from starting. */
    @Suppress("DEPRECATION")
    private fun closeWindows() { runCatching { sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)) } }

    override fun onResume() { super.onResume(); front = true; main.post(watch); main.postDelayed({ if (!started) { Log.add("something else is in front, the keyboard was not chosen"); finish() } }, 5000) }
    override fun onPause() { front = false; main.removeCallbacksAndMessages(null); super.onPause(); if (started && !isFinishing) finish() }
    override fun onDestroy() { if (started) closeWindows(); super.onDestroy() }
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && !started) { started = true; begin() } }

    /** Also ends when somebody chooses it with the TV's own remote. */
    private val watch = object : Runnable { override fun run() { if (Chosen.ours(this@KeyboardActivity)) success() else main.postDelayed(this, 200) } }

    private fun begin() {
        val all = imm.enabledInputMethodList
        if (all.none { it.packageName == packageName }) { Log.add("our keyboard is not in Android's list; there: ${all.joinToString { it.id }}"); return settings() }
        val rows = rows(all)
        val m = resources.displayMetrics
        ys = PickerRows.tries(m.heightPixels / m.density.toDouble(), rows.size, rows.indexOf(packageName))
        val old = getSharedPreferences("app", MODE_PRIVATE).getFloat("pickerY", -1f).toDouble()
        if (old > 0) ys = listOf(old) + ys
        open()
    }

    /** The packages of the window's rows from top to bottom: by name, one row for each language of a keyboard. */
    private fun rows(all: List<InputMethodInfo>): List<String> = all.sortedBy { it.loadLabel(packageManager).toString().lowercase() }.flatMap { i ->
        val langs = runCatching { imm.getEnabledInputMethodSubtypeList(i, true).count { !it.isAuxiliary } }.getOrDefault(1)
        List(langs.coerceAtLeast(1)) { i.packageName }
    }

    private fun open() {
        if (done || !front) return
        if (!hasWindowFocus()) return press()
        // Android refuses until it has noticed that this screen is in front, so it is asked again until the window is there.
        var asked = 0L
        until(4000, {
            val now = android.os.SystemClock.uptimeMillis()
            if (hasWindowFocus() && now - asked > 500) { asked = now; imm.showInputMethodPicker() }
            !hasWindowFocus()
        }) { shown ->
            if (!shown) { Log.add("Android's keyboard window did not open"); settings() }
            else if (!Touch.present(this)) words.text = "Choose TV Link keyboard 2 with the TV's remote"
            else main.postDelayed(::press, 500)
        }
    }

    private fun press() {
        if (done || !front) return
        if (n >= ys.size) { Log.add("our keyboard could not be chosen by touch"); words.text = "Choose TV Link keyboard 2 with the TV's remote"; if (hasWindowFocus()) imm.showInputMethodPicker(); return }
        if (hasWindowFocus()) return open()
        val y = ys[n++]
        Thread {
            // Looked at again right before the press: the window must still be the one in front.
            val r = if (front && !hasWindowFocus()) Touch.touch(applicationContext, "down", 0.5, y).ifEmpty { Thread.sleep(60); Touch.touch(applicationContext, "up", 0.5, y) } else ""
            main.post {
                if (r.isNotEmpty()) { Log.add("no touch for choosing the keyboard: $r"); words.text = "Choose TV Link keyboard 2 with the TV's remote" }
                else until(900, { Chosen.ours(this) }) { ok ->
                    if (ok) { getSharedPreferences("app", MODE_PRIVATE).edit().putFloat("pickerY", y.toFloat()).apply(); success() } else open()
                }
            }
        }.start()
    }

    private fun success() {
        if (done) return
        done = true; Log.add("our keyboard is chosen again, presses: $n")
        words.text = "The phone's arrows are on"; main.postDelayed(::finish, 900)
    }

    private fun settings() {
        if (done) return
        done = true
        android.widget.Toast.makeText(this, "Choose Input Method, then TV Link keyboard 2", android.widget.Toast.LENGTH_LONG).show()
        Chosen.settings(this); finish()
    }

    private fun until(ms: Long, what: () -> Boolean, then: (Boolean) -> Unit) {
        val end = android.os.SystemClock.uptimeMillis() + ms
        fun look() { if (done || !front) return; if (what()) then(true) else if (android.os.SystemClock.uptimeMillis() > end) then(false) else main.postDelayed(::look, 80) }
        look()
    }
}

/** Where a row of Android's keyboard window is: it stands in the middle of the screen, a title above equal rows. */
object PickerRows {
    private const val TITLE = 52.0
    private const val ROW = 48.0
    private const val FOOT = 8.0

    /** Heights to press at, 0 to 1 down the screen, the likeliest first. [h] is the screen's height in dp. */
    fun tries(h: Double, rows: Int, at: Int): List<Double> {
        val top = (h - (TITLE + rows * ROW + FOOT)) / 2
        val y = top + TITLE + (at + 0.5) * ROW
        return listOf(0.0, 20.0, -20.0, 40.0, -40.0, 60.0, -60.0, 80.0).map { (y + it) / h }.filter { it in 0.1..0.95 }
    }
}
