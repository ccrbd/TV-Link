package com.tvlink.tv

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.util.DisplayMetrics
import android.view.MotionEvent
import android.view.WindowManager

/**
 * Touches on the TV screen, anywhere: also pop-up menus of other apps, which our keyboard's keys cannot reach.
 *
 * This TV's screen-share helper (com.screenshare.platform, part of the system, used by MaxhubShare for its
 * "touch the TV from the phone") offers a touch service to every app. We call it exactly the way MaxhubShare does:
 * call 5 = one touch (action, finger, x, y in screen pixels, pressure). MaxhubShare never sets a size (call 1), nor do we.
 */
object Touch {
    private val SERVICE = ComponentName("com.screenshare.platform", "com.cvte.screenshare.support.server.TouchEventService")
    private const val DESCRIPTOR = "com.cvte.screenshare.support.ITouchEventService"
    private const val TOUCH = 5

    @Volatile private var binder: IBinder? = null
    @Volatile private var binding = false
    private var w = 1920; private var h = 1080

    /** Whether this TV has the helper at all. */
    fun present(c: Context) = runCatching { c.packageManager.getServiceInfo(SERVICE, 0); true }.getOrDefault(false)

    private val link = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder) {
            binder = b; binding = false
            Log.add("touch: connected to the screen-share helper (${w}x$h)")
        }
        override fun onServiceDisconnected(n: ComponentName) { binder = null }
        override fun onBindingDied(n: ComponentName) { binder = null; binding = false }
    }

    private fun connect(c: Context) {
        if (binder?.isBinderAlive == true || binding) return
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") (c.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        if (m.widthPixels > 0) { w = m.widthPixels; h = m.heightPixels }
        binding = runCatching { c.applicationContext.bindService(Intent().setComponent(SERVICE), link, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!binding) Log.add("touch: this TV has no screen-share helper")
    }

    private fun call(code: Int, args: Parcel.() -> Unit): Boolean {
        val b = binder ?: return false
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR); data.args()
            b.transact(code, data, reply, 0); reply.readException(); true
        } catch (e: Exception) { Log.add("touch: $e"); false } finally { data.recycle(); reply.recycle() }
    }

    /**
     * One step of a touch: [a] is "down", "move" or "up", and [x], [y] are 0 to 1 across the screen.
     * Returns a message for the user, or "" when sent.
     */
    fun touch(c: Context, a: String, x: Double, y: Double): String {
        val action = when (a) { "down" -> MotionEvent.ACTION_DOWN; "move" -> MotionEvent.ACTION_MOVE; "up" -> MotionEvent.ACTION_UP; else -> return "Unknown touch" }
        if (x.isNaN() || y.isNaN()) return "Unknown touch"
        connect(c)
        if (binder == null) {
            // The first touch waits for the helper (it starts on demand), at most about a second.
            repeat(20) { if (binder == null) Thread.sleep(50) }
        }
        if (binder == null) return if (present(c)) "The TV's touch helper did not answer" else "This TV cannot be touched from the phone"
        val px = (x.coerceIn(0.0, 1.0) * (w - 1)).toFloat(); val py = (y.coerceIn(0.0, 1.0) * (h - 1)).toFloat()
        return if (call(TOUCH) { writeInt(action); writeLong(0); writeFloat(px); writeFloat(py); writeFloat(1f) }) "" else "The TV did not take the touch"
    }
}
