package com.arjun.mytvcast

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object AppUpdater {

    fun cleanupOldApks(context: android.content.Context) {
        try {
            val dirs = listOfNotNull(
                File(context.cacheDir, "updates"),
                context.externalCacheDir?.let { File(it, "updates") }
            )
            for (d in dirs) {
                if (d.exists() && d.isDirectory) {
                    d.listFiles()?.forEach { f ->
                        if (f.isFile) try { f.delete() } catch (_: Exception) {}
                    }
                }
            }
            val roots = listOfNotNull(
                context.cacheDir, context.externalCacheDir,
                context.filesDir, context.getExternalFilesDir(null)
            )
            for (r in roots) {
                r.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".apk", true)) {
                        try { f.delete() } catch (_: Exception) {}
                    }
                }
            }
        } catch (_: Exception) {}
    }

    private const val API =
        "https://api.github.com/repos/arjunyadav8525/my-tv-cast/releases/latest"
    private const val CH_ID = "mytvcast_updates"
    private var autoChecked = false

    fun check(activity: Activity, manual: Boolean) {
        if (!manual && autoChecked) return
        if (!manual) autoChecked = true
        if (manual) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2028)
            }
            Toast.makeText(activity, LangManager.tf(activity,"upd_checking"), Toast.LENGTH_SHORT).show()
        }
        val curVer = try {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "2.2"
        } catch (_: Exception) { "2.2" }

        thread {
            try {
                val conn = (URL(API).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "MyCloudFile-Updater")
                    connectTimeout = 10000
                    readTimeout = 10000
                }
                if (conn.responseCode !in 200..299) {
                    if (manual) uiToast(activity, LangManager.tf(activity,"upd_latest",curVer))
                    return@thread
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                val latest = tag.removePrefix("v").removePrefix("V")
                val notes = json.optString("body", "").take(250)
                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name", "").endsWith(".apk", true)) {
                            apkUrl = a.optString("browser_download_url", "")
                            break
                        }
                    }
                }
                if (latest.isEmpty() || apkUrl.isEmpty() || !isNewer(latest, curVer)) {
                    if (manual) uiToast(activity, LangManager.tf(activity,"upd_latest",curVer))
                    return@thread
                }
                val prefs = activity.getSharedPreferences("updater_prefs", Context.MODE_PRIVATE)
                val skipped = prefs.getString("skipped_ver", "") ?: ""
                if (!manual) showNotif(activity, latest)
                if (!manual && skipped == latest) return@thread

                activity.runOnUiThread {
                    if (activity.isFinishing) return@runOnUiThread
                    val msg = buildString {
                        appendLine(LangManager.tf(activity,"upd_avail_m",latest,curVer))
                        appendLine()
                        if (notes.isNotBlank()) {
                            appendLine(notes)
                            appendLine()
                        }
                        
                    }
                    AlertDialog.Builder(activity)
                        .setTitle(LangManager.tf(activity,"upd_avail_t",latest))
                        .setMessage(msg)
                        .setPositiveButton(LangManager.tf(activity,"upd_now")) { _, _ ->
                            downloadApk(activity, apkUrl, latest)
                        }
                        .setNegativeButton(LangManager.tf(activity,"later")) { _, _ ->
                            prefs.edit().putString("skipped_ver", latest).apply()
                        }
                        .show()
                }
            } catch (e: Exception) {
                if (manual) uiToast(activity, LangManager.tf(activity,"upd_fail",e.message?:""))
            }
        }
    }

    private fun downloadApk(activity: Activity, apkUrl: String, ver: String) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 36, 56, 20)
        }
        val statusTv = TextView(activity).apply { text = "Downloading v$ver... 0%" }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        box.addView(statusTv)
        box.addView(bar)
        val dlg = AlertDialog.Builder(activity)
            .setTitle(LangManager.tf(activity,"upd_dl"))
            .setView(box)
            .setCancelable(false)
            .show()

        thread {
            try {
                val outDir = File(activity.cacheDir, "updates").apply { mkdirs() }
                cleanupOldApks(activity)
                val apkFile = File(outDir, "MyCloudFile-v$ver.apk")
                val conn = openFollow(apkUrl)
                val total = conn.contentLengthLong
                conn.inputStream.use { inp ->
                    FileOutputStream(apkFile).use { out ->
                        val buf = ByteArray(16384)
                        var got = 0L
                        var n: Int
                        while (inp.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                            got += n
                            if (total > 0) {
                                val pct = ((got * 100L) / total).toInt().coerceIn(0, 100)
                                activity.runOnUiThread {
                                    bar.progress = pct
                                    statusTv.text = "Downloading v$ver... $pct%"
                                }
                            }
                        }
                    }
                }
                activity.runOnUiThread {
                    dlg.dismiss()
                    installApk(activity, apkFile)
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    dlg.dismiss()
                    Toast.makeText(activity, LangManager.tf(activity,"upd_dl_fail",e.message?:""), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun installApk(activity: Activity, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            AlertDialog.Builder(activity)
                .setTitle(LangManager.tf(activity,"upd_perm_t"))
                .setMessage(
                    LangManager.tf(activity,"upd_perm_m")
                )
                .setPositiveButton(LangManager.tf(activity,"upd_settings")) { _, _ ->
                    val i = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    activity.startActivity(i)
                    AlertDialog.Builder(activity)
                        .setTitle(LangManager.tf(activity,"upd_ready_t"))
                        .setMessage(LangManager.tf(activity,"upd_ready_m"))
                        .setPositiveButton(LangManager.tf(activity,"upd_install")) { _, _ -> installApk(activity, apkFile) }
                        .setNegativeButton(LangManager.tf(activity,"later"), null)
                        .show()
                }
                .setNegativeButton(LangManager.tf(activity,"later"), null)
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }

    private fun showNotif(activity: Activity, ver: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val ok = ContextCompat.checkSelfPermission(
                activity, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!ok) return
        }
        val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "App Updates", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val open = Intent(activity, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            activity, 2027, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(activity, CH_ID)
            .setSmallIcon(R.drawable.ic_tv)
            .setContentTitle(LangManager.tf(activity,"upd_notif_t",ver))
            .setContentText(LangManager.tf(activity,"upd_notif_m"))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(2027, n)
    }

    private fun openFollow(startUrl: String): HttpURLConnection {
        var url = startUrl
        repeat(5) {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MyCloudFile-Updater")
                connectTimeout = 15000
                readTimeout = 30000
            }
            val code = c.responseCode
            if (code in 301..308) {
                val loc = c.getHeaderField("Location") ?: return c
                c.disconnect()
                url = loc
            } else {
                return c
            }
        }
        return URL(url).openConnection() as HttpURLConnection
    }

    private fun isNewer(latest: String, current: String): Boolean {
        val a = latest.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val b = current.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val len = maxOf(a.size, b.size)
        for (i in 0 until len) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun uiToast(a: Activity, msg: String) {
        a.runOnUiThread { Toast.makeText(a, msg, Toast.LENGTH_SHORT).show() }
    }
}
