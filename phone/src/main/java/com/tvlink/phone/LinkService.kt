package com.tvlink.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Keeps the phone connected and its videos available to the TV while the app is closed or the screen is off. */
class LinkService : Service() {
    companion object {
        val visible = MutableStateFlow(false)
        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, LinkService::class.java)) } }
        private const val QUIET_MS = 3 * 60_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var cpu: PowerManager.WakeLock
    private lateinit var radio: WifiManager.WifiLock

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("link", "Connected to the TV", NotificationManager.IMPORTANCE_LOW))
        show(note(Player()))
        cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvlink:play").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        radio = applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvlink:play").apply { setReferenceCounted(false) }
        Tv.start()
        // The phone has to stay awake only while the TV plays something that is stored on it.
        val mine = combine(Tv.player, Tv.queue) { p, q -> p.on && p.state != "error" && q.items.drop(q.index.coerceAtLeast(0)).any { it.dev == Tv.me } }.distinctUntilChanged()
        scope.launch { mine.collectLatest { on -> if (on) { cpu.acquire(12 * 3600_000L); radio.acquire() } else { delay(20_000); free() } } }
        scope.launch { combine(mine, visible) { m, v -> m || v }.distinctUntilChanged().collectLatest { needed -> if (!needed) { delay(QUIET_MS); Tv.stop(); stopSelf() } } }
        scope.launch { combine(Tv.player, Tv.link) { p, l -> Triple(p.state, p.title, l) }.distinctUntilChanged().collectLatest { delay(200); getSystemService(NotificationManager::class.java).notify(1, note(Tv.player.value)) } }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        show(note(Tv.player.value))
        when (i?.action) { "toggle", "next", "stop" -> Tv.play(i.action!!); else -> Tv.start() }
        return START_NOT_STICKY
    }

    private fun show(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(1, n)
    }

    private fun note(p: Player): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun act(a: String, label: String) = Notification.Action.Builder(null, label, PendingIntent.getForegroundService(this, a.hashCode(), Intent(this, LinkService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        return Notification.Builder(this, "link").setSmallIcon(R.drawable.note).setContentIntent(open).setOngoing(true).setShowWhen(false).apply {
            if (p.on) {
                setContentTitle(p.title); setContentText(p.msg.ifEmpty { "On ${Tv.noteName()}" })
                addAction(act("toggle", if (p.state == "playing") "Pause" else "Play")); addAction(act("next", "Next")); addAction(act("stop", "Stop"))
            } else setContentTitle(if (Tv.link.value == Link.ON) "Connected to ${Tv.noteName()}" else "Looking for ${Tv.noteName()}…")
        }.build()
    }

    private fun free() { if (cpu.isHeld) cpu.release(); if (radio.isHeld) radio.release() }
    override fun onDestroy() { scope.cancel(); free(); if (!visible.value) Tv.stop(); super.onDestroy() }
}
