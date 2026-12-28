package com.tvlink.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

/** Keeps the control server alive in the background. */
class LinkService : Service() {
    companion object {
        @Volatile var running = false
        fun start(c: Context) {
            val i = Intent(c, LinkService::class.java)
            runCatching { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) }
                .onFailure { Log.add("service start failed: $it") }
        }
    }

    private var server: ControlServer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastTick = 0L
    private var nsd: NsdManager.RegistrationListener? = null
    private var advertised: String? = null

    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) { Log.add("network up ${lanAddress()}"); handler.postDelayed({ advertise() }, 1500) }
        override fun onLost(n: Network) { Log.add("network lost") }
    }
    private val chosen = object : ContentObserver(handler) {
        override fun onChange(self: Boolean) { Log.add("selected keyboard is now ${Chosen.id(this@LinkService).ifEmpty { "none" }}") }
    }
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (lastTick != 0L && now - lastTick > 25_000) Log.add("paused for ${(now - lastTick) / 1000}s (TV asleep or app frozen)")
            lastTick = now
            if (server?.isAlive != true) startServer()
            if (advertised != lanAddress()) advertise()
            StartJob.keep(this@LinkService)
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        running = true
        Log.add("service started, version ${BuildConfig.VERSION_NAME}")
        Chosen.note(this)
        StartSync.keep(this)
        contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, chosen)
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(NetworkRequest.Builder().build(), net)
        tick.run()
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int) = START_STICKY

    private fun startServer() {
        runCatching { server = ControlServer(applicationContext).also { it.start(15_000, false) } }
            .onFailure { Log.add("server failed: $it") }
    }

    /** Lets phones on the same network find this TV by itself. Repeated when the address changes. */
    private fun advertise() {
        val ip = lanAddress()
        if (ip == null || ip == advertised || !running) return
        val m = getSystemService(NsdManager::class.java)
        nsd?.let { runCatching { m.unregisterService(it) } }
        val info = NsdServiceInfo().apply {
            serviceName = "TV Link ${Devices.tvId.take(4)}"; serviceType = "_tvlink._tcp"; port = PORT
            setAttribute("id", Devices.tvId); setAttribute("name", Build.MODEL.take(40))
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.add("discovery failed: $e"); handler.post { advertised = null } }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        nsd = l; advertised = ip
        runCatching { m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { advertised = null }
    }

    private fun notification(): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("link", "TV Link", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "link")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(R.drawable.icon).setContentTitle("TV Link is ready")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    override fun onDestroy() {
        Log.add("service stopped")
        running = false
        handler.removeCallbacksAndMessages(null)
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(net) }
        contentResolver.unregisterContentObserver(chosen)
        runCatching { nsd?.let { getSystemService(NsdManager::class.java).unregisterService(it) } }
        server?.stop()
        ScreenView.stop()
        super.onDestroy()
    }
}
