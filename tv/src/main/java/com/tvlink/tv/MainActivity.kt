package com.tvlink.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.videolan.libvlc.LibVLC

/** What is on the TV when nothing plays: how to connect, and the few things to set up once. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var address: TextView
    private lateinit var code: TextView
    private lateinit var status: TextView
    private lateinit var resume: Button
    private lateinit var keyboard: Button
    private lateinit var screen: Button
    private val refresh = object : Runnable { override fun run() { update(); main.postDelayed(this, 1000) } }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        LinkService.start(this)
        warmUp()
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        info.addView(text("TV Link", 34f, ACCENT, true))
        info.addView(text("Open TV Link on your phone and enter this code", 18f, DIM).apply { setPadding(0, dp(20), 0, 0) })
        code = text("", 60f, Color.WHITE, true).apply { letterSpacing = 0.15f }; info.addView(code)
        address = text("", 18f, DIM).apply { setPadding(0, dp(10), 0, 0) }; info.addView(address)
        status = text("", 18f, Color.WHITE).apply { setPadding(0, dp(24), 0, 0) }; info.addView(status)

        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        resume = button("") { val r = Playback.command(this, "play", 0); if (r.isNotEmpty()) toast(r) }; menu.addView(resume)
        keyboard = button("") { openKeyboardSettings() }; menu.addView(keyboard)
        screen = button("") { if (!ScreenView.allowed) ScreenView.ask(this) else toast("Already allowed") }; menu.addView(screen)
        menu.addView(button("Forget all phones and computers") {
            AlertDialog.Builder(this).setTitle("Forget all phones and computers?").setMessage("Each one will need a new code.")
                .setPositiveButton("Forget") { _, _ -> Devices.forgetAll(); ControlServer.dropAll(); update() }
                .setNegativeButton("Cancel", null).show().apply {
                    // Android keeps keyboards away from plain pop-ups, and with them the phone's remote.
                    window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                    getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
                }
        })
        menu.addView(text("Version ${BuildConfig.VERSION_NAME}", 14f, DIM).apply { setPadding(dp(16), dp(16), 0, 0) })

        setContentView(LinearLayout(this).apply {
            setBackgroundColor(Color.rgb(12, 24, 26)); setPadding(dp(56), dp(36), dp(56), dp(36))
            addView(info, LinearLayout.LayoutParams(0, -1, 1.15f))
            addView(menu, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(40) })
        })
        update()
        (if (resume.visibility == android.view.View.VISIBLE) resume else keyboard).requestFocus()
    }

    /** The very first start of the video engine took 37 seconds on the real TV, so do it once ahead of time. */
    private fun warmUp() {
        val p = getSharedPreferences("app", MODE_PRIVATE)
        if (p.getInt("warm", 0) == BuildConfig.VERSION_CODE) return
        Thread {
            runCatching { LibVLC(applicationContext, arrayListOf("--no-stats")).release() }
            p.edit().putInt("warm", BuildConfig.VERSION_CODE).apply()
        }.start()
    }

    private fun update() {
        val ip = lanAddress()
        address.text = if (ip == null) "The TV has no network" else "On a computer: http://$ip:$PORT"
        code.text = Devices.code
        val on = ControlServer.connected; val known = Devices.names()
        status.text = when {
            on.isNotEmpty() -> "Connected: " + on.joinToString(", ")
            known.isNotEmpty() -> "Paired: " + known.joinToString(", ")
            else -> ""
        }
        val next = Queue.current() ?: Queue.first()
        resume.visibility = if (next == null) android.view.View.GONE else android.view.View.VISIBLE
        resume.text = "▶  " + (next?.title ?: "")
        keyboard.text = if (KeyboardService.instance != null) "✓  Remote control is on" else "Turn on remote control (choose TV Link keyboard 2)"
        screen.text = if (ScreenView.allowed) "✓  Screen view is allowed" else "Allow seeing this screen on the phone"
    }

    /** The TV maker removed Android's own keyboard page but has one of its own. */
    private fun openKeyboardSettings() {
        val tries = listOf(
            Intent().setClassName("com.cvte.settings", "com.cvte.settings.InputMethodLanguageActivity"),
            Intent().setClassName("com.cvte.settings", "com.cvte.settings.Settings\$GeneralSettings"),
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
        )
        if (tries.none { runCatching { startActivity(it) }.isSuccess }) getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }

    override fun onResume() { super.onResume(); refresh.run() }
    override fun onPause() { main.removeCallbacks(refresh); super.onPause() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(s: String, size: Float, c: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(c); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun button(s: String, f: () -> Unit) = Button(this).apply {
        fun look(has: Boolean) { background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(if (has) Color.rgb(28, 120, 108) else Color.rgb(24, 46, 50)) } }
        text = s; isAllCaps = false; textSize = 18f; gravity = Gravity.START or Gravity.CENTER_VERTICAL; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        setOnClickListener { f() }; setTextColor(Color.WHITE); look(false); stateListAnimator = null
        setPadding(dp(20), dp(14), dp(20), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        setOnFocusChangeListener { _, has -> look(has) }
    }

    private companion object { val ACCENT = Color.rgb(94, 200, 168); val DIM = Color.rgb(160, 180, 180) }
}
