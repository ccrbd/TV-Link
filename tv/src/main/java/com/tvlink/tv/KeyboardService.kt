package com.tvlink.tv

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo

/**
 * A keyboard with no on-screen keys. When it is the selected keyboard, text and real key
 * presses from a paired phone go straight to whichever app is in front.
 */
class KeyboardService : InputMethodService() {
    companion object { @Volatile var instance: KeyboardService? = null }

    override fun onCreate() {
        super.onCreate(); instance = this; Log.add("keyboard ON"); ControlServer.stateChanged()
        // This TV never tells apps that it has started, but Android always starts the selected keyboard,
        // also again after the TV closes it. So the keyboard starts everything else.
        LinkService.start(this)
    }
    override fun onDestroy() { instance = null; Log.add("keyboard OFF"); ControlServer.stateChanged(); super.onDestroy() }
    override fun onCreateInputView(): View? = null
    override fun onEvaluateInputViewShown() = false
    override fun onEvaluateFullscreenMode() = false

    private val editing get() = currentInputEditorInfo?.let { it.inputType != 0 } == true

    fun type(s: String): String {
        val ic = currentInputConnection ?: return "Nothing on the TV can take text now"
        if (!editing) return "Select a text box on the TV first"
        return if (ic.commitText(s, 1)) "" else "The TV app did not take the text"
    }

    fun key(code: Int): String {
        val ic = currentInputConnection ?: return "Nothing on the TV can take keys now"
        // Not sendDownUpKeyEvents(): it sets FLAG_KEEP_TOUCH_MODE, so arrows would do nothing after a mouse click.
        val t = SystemClock.uptimeMillis()
        var ok = true
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) ok = ic.sendKeyEvent(
            KeyEvent(t, t, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD, InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD)
        ) && ok
        return if (ok) "" else "The TV app did not take the key"
    }

    fun enter(): String {
        val ic = currentInputConnection ?: return "Nothing on the TV can take keys now"
        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        if (editing && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED && ic.performEditorAction(action)) return ""
        return key(KeyEvent.KEYCODE_ENTER)
    }
}
