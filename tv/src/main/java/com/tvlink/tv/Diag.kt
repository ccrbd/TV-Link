package com.tvlink.tv

import android.content.Context
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

/** Read-only looks at other apps on the TV, for finding how to reach parts of the screen our keyboard cannot. */
object Diag {
    @Suppress("DEPRECATION")
    fun pkg(c: Context, name: String): JSONObject = runCatching {
        val pm = c.packageManager
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS or PackageManager.GET_INTENT_FILTERS
        val i = pm.getPackageInfo(name, flags); val ai = i.applicationInfo!!
        fun list(a: Array<out ComponentInfo>?, perm: (ComponentInfo) -> String?) = JSONArray().apply {
            a?.forEach { x -> put(JSONObject().put("name", x.name).put("exported", x.exported).put("permission", perm(x) ?: "")) }
        }
        JSONObject().put("package", name).put("version", i.versionName).put("uid", ai.uid)
            .put("system", ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0)
            .put("file", ai.sourceDir)
            .put("activities", list(i.activities) { (it as android.content.pm.ActivityInfo).permission })
            .put("services", list(i.services) { (it as android.content.pm.ServiceInfo).permission })
            .put("receivers", list(i.receivers) { (it as android.content.pm.ActivityInfo).permission })
            .put("providers", list(i.providers) { (it as android.content.pm.ProviderInfo).readPermission })
            .put("uses", JSONArray(i.requestedPermissions?.toList() ?: emptyList<String>()))
            .put("defines", JSONArray(i.permissions?.map { "${it.name} level=${it.protectionLevel}" } ?: emptyList<String>()))
    }.getOrElse { JSONObject().put("error", it.toString()) }

    fun apk(c: Context, name: String): NanoHTTPD.Response = runCatching {
        val f = File(c.packageManager.getApplicationInfo(name, 0).sourceDir)
        NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/vnd.android.package-archive", FileInputStream(f), f.length())
    }.getOrElse { NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, "text/plain", it.toString()) }
}
