package com.tvlink.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Log.add("auto-start: ${i.action?.substringAfterLast('.')}")
        LinkService.start(c)
    }
}
