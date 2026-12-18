package com.tvlink.phone

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.StopScreenShare
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Show this phone's screen on the TV: start, stop, and whether the sound goes too. */
@Composable
fun ShareScreenCard() {
    val c = LocalContext.current
    val prefs = remember { c.getSharedPreferences("ui", 0) }
    val cast by CastService.state.collectAsState()
    val link by Tv.link.collectAsState()
    var sound by remember { mutableStateOf(prefs.getBoolean("castSound", true)) }
    val canSound = Build.VERSION.SDK_INT >= 29
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == Activity.RESULT_OK && d != null) CastService.start(c, r.resultCode, d, sound)
    }
    fun ask() = capture.launch(c.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ask() }
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = if (cast.on) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp)) {
            if (cast.on || cast.starting) {
                Text(if (cast.on) "This phone is showing on ${Tv.name.value}" else "Starting…", style = MaterialTheme.typography.titleMedium)
                if (cast.on) Text(if (cast.sound) "With sound from apps that allow it" else "Without sound", style = MaterialTheme.typography.bodySmall)
                OutlinedButton({ CastService.stop(c) }, Modifier.padding(top = 10.dp).fillMaxWidth()) { Icon(Icons.Rounded.StopScreenShare, null); Spacer(Modifier.width(8.dp)); Text("Stop showing this phone") }
            } else {
                Text("Show this phone on the TV", style = MaterialTheme.typography.titleMedium)
                Text("Everything on this phone's screen appears on the TV, live.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (canSound) Row(Modifier.fillMaxWidth().clickable { sound = !sound; prefs.edit().putBoolean("castSound", sound).apply() }.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Sound on the TV")
                        Text("From apps that allow it. Some film apps do not.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(sound, { sound = it; prefs.edit().putBoolean("castSound", it).apply() })
                }
                Button({
                    if (sound && canSound && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) mic.launch(Manifest.permission.RECORD_AUDIO) else ask()
                }, Modifier.padding(top = 10.dp).fillMaxWidth(), enabled = link == Link.ON) { Icon(Icons.Rounded.ScreenShare, null); Spacer(Modifier.width(8.dp)); Text("Show this phone") }
                if (cast.msg.isNotEmpty()) Text(cast.msg, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
