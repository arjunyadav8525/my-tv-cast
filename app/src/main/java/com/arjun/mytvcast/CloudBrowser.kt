package com.arjun.mytvcast

import android.app.*
import android.content.Context
import android.graphics.Color
import android.util.Base64
import android.webkit.CookieManager
import android.widget.*
import org.json.*
import java.io.*
import java.net.*
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

object CloudBrowser {

    fun clearServiceCookies(context: android.content.Context, serviceKey: String) {
        try {
            val cm = android.webkit.CookieManager.getInstance()
            val domains = when (serviceKey.lowercase()) {
                "terabox" -> listOf("https://www.terabox.com", "https://terabox.com", "https://1024terabox.com")
                "gdrive", "googledrive" -> listOf("https://drive.google.com", "https://accounts.google.com")
                "onedrive" -> listOf("https://onedrive.live.com", "https://login.live.com")
                "dropbox" -> listOf("https://www.dropbox.com", "https://dropbox.com")
                else -> emptyList()
            }
            domains.forEach { url ->
                val raw = cm.getCookie(url) ?: ""
                raw.split(";").map { it.trim().substringBefore("=") }.filter { it.isNotEmpty() }.forEach { k ->
                    cm.setCookie(url, "$k=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/")
                }
            }
            cm.flush()
            context.getSharedPreferences("cloud_auth_prefs", android.content.Context.MODE_PRIVATE)
                .edit().remove("cookie_${serviceKey.lowercase()}").apply()
            CloudResolver.clearCache()
        } catch (e: Exception) {}
    }


    fun serviceDomains(k: String) = when (k.lowercase()) {
        "terabox" -> listOf("https://www.1024terabox.com","https://www.terabox.com","https://www.terabox.app")
        "gdrive","googledrive" -> listOf("https://drive.google.com","https://accounts.google.com")
        "onedrive" -> listOf("https://onedrive.live.com","https://login.live.com")
        "dropbox" -> listOf("https://www.dropbox.com","https://dropbox.com")
        else -> emptyList()
    }
    fun syncServiceCookies(ctx: Context, k: String): String {
        val ck = CloudResolver.getWebCookies(serviceDomains(k)) ?: ""
        if (ck.isNotBlank()) ctx.getSharedPreferences("cloud_auth_prefs", Context.MODE_PRIVATE)
            .edit().putString("cookie_${k.lowercase()}", ck).apply()
        return ck
    }
    fun isConnected(ctx: Context, k: String): Boolean {
        val key = k.lowercase()
        val p = ctx.getSharedPreferences("cloud_auth_prefs", Context.MODE_PRIVATE)
        if (key == "webdav") return !p.getString("dav_url","").isNullOrBlank()
        val live = syncServiceCookies(ctx, key)
        val saved = p.getString("cookie_$key","") ?: ""
        val all = "$live; $saved"
        return when (key) {
            "terabox" -> all.contains("ndus=") || all.contains("BDUSS=")
            "gdrive","googledrive" -> all.contains("SID=") || all.contains("SAPISID=") || !CloudResolver.gdriveAccessToken.isNullOrBlank()
            "onedrive" -> all.contains("RPSSecAuth=") || all.contains("WLSSC=") || all.contains("MSPAuth=")
            "dropbox" -> all.contains("jar=") || all.contains("t=") || all.contains("gvc=")
            else -> false
        }
    }
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
    data class Entry(val name: String, val path: String, val isDir: Boolean, val size: Long = 0L, val dlink: String = "")

    fun open(
        activity: Activity, tbCookie: String,
        onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit,
        onNativePicker: () -> Unit, onTbLogin: () -> Unit
    ) {
        val opts = arrayOf("TeraBox Folders (My Account)", "Google Drive / OneDrive / Dropbox (No API Key)", "WebDAV / pCloud (Email & Password)")
        AlertDialog.Builder(activity).setTitle("Browse Cloud Folders").setItems(opts) { _, w ->
            when (w) {
                0 -> openTb(activity, "/", tbCookie, onPlay, onTbLogin)
                1 -> { Toast.makeText(activity, "Side menu se Google Drive / OneDrive / Dropbox chunein", Toast.LENGTH_LONG).show(); onNativePicker() }
                2 -> openWebDavPrompt(activity, onPlay)
            }
        }.setNegativeButton("Close", null).show()
    }

    private fun collectTbCookies(rawCk: String): String {
        val jar = linkedMapOf<String, String>()
        fun add(s: String?) {
            s?.split(";")?.forEach { part ->
                val i = part.indexOf('=')
                if (i > 0) {
                    val k = part.substring(0, i).trim(); val v = part.substring(i + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) jar[k] = v
                }
            }
        }
        val r = rawCk.trim()
        if (r.isNotBlank()) add(if (r.contains("=")) r else "ndus=$r")
        try {
            val cm = CookieManager.getInstance()
            listOf("https://www.1024terabox.com", "https://dm.1024terabox.com", "https://www.terabox.com", "https://www.terabox.app").forEach { add(cm.getCookie(it)) }
        } catch (_: Exception) {}
        return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun getWithCookies(startUrl: String, ck: String, ref: String): Pair<String, String> {
        var cur = startUrl
        repeat(6) {
            val c = (URL(cur).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false; connectTimeout = 15000; readTimeout = 20000
                setRequestProperty("Cookie", ck); setRequestProperty("User-Agent", UA)
                setRequestProperty("Referer", ref); setRequestProperty("Accept", "application/json,text/html,*/*")
            }
            val code = c.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location"); c.disconnect()
                if (loc.isNullOrBlank()) return cur to ""
                cur = URL(URL(cur), loc).toString()
            } else {
                val st = if (code in 200..299) c.inputStream else c.errorStream
                val txt = st?.bufferedReader()?.use { it.readText() } ?: ""
                c.disconnect(); return cur to txt
            }
        }
        return cur to ""
    }

    fun openTb(a: Activity, dir: String, rawCk: String, onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit, onLogin: () -> Unit) {
        val ck = collectTbCookies(rawCk)
        if (!ck.contains("ndus=")) {
            AlertDialog.Builder(a).setTitle("TeraBox Login").setMessage("Folders dekhne ke liye TeraBox login karein (koi API key nahi lagegi).")
                .setPositiveButton("Login TeraBox") { _, _ -> onLogin() }.setNegativeButton("Cancel", null).show(); return
        }
        val st = TextView(a).apply { text = "Loading $dir..."; setPadding(36, 20, 36, 12); setTextColor(Color.parseColor("#38BDF8")) }
        val lv = ListView(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(st); addView(lv) }
        val dlg = AlertDialog.Builder(a).setTitle("TeraBox: $dir").setView(box).setNeutralButton("Login Again") { _, _ -> onLogin() }.setNegativeButton("Close", null).show()
        thread {
            try {
                val (finalUrl, html) = getWithCookies("https://www.1024terabox.com/main", ck, "https://www.1024terabox.com/")
                val uo = URL(finalUrl)
                val host = if (uo.host.contains("tera", true) || uo.host.contains("dubox", true)) "${uo.protocol}://${uo.host}" else "https://www.1024terabox.com"
                val jt = Regex("fn(?:%28|\\()(?:\"|%22)([A-Fa-f0-9]{20,})(?:\"|%22)").find(html)?.groupValues?.get(1)
                    ?: Regex("\"jsToken\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1) ?: ""
                val api = "$host/api/list?app_id=250528&web=1&channel=dubox&clienttype=0&jsToken=${URLEncoder.encode(jt, "UTF-8")}&order=name&desc=0&dir=${URLEncoder.encode(dir, "UTF-8")}&num=100&page=1"
                val (_, body) = getWithCookies(api, ck, "$host/main")
                if (!body.trim().startsWith("{")) {
                    a.runOnUiThread { st.text = "TeraBox page block hua. Login Again try karein." }; return@thread
                }
                val j = JSONObject(body); val errno = j.optInt("errno", -1)
                if (errno != 0) {
                    a.runOnUiThread { st.text = "TeraBox error (errno=$errno). Login Again dabayein." }; return@thread
                }
                val arr = j.optJSONArray("list") ?: JSONArray(); val items = mutableListOf<Entry>()
                if (dir != "/") items.add(Entry(".. (Back)", dir.substringBeforeLast("/", "").ifBlank { "/" }, true))
                for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); items.add(Entry(o.optString("server_filename", "File"), o.optString("path", ""), o.optInt("isdir", 0) == 1, o.optLong("size", 0), o.optString("dlink", ""))) }
                a.runOnUiThread {
                    if (!dlg.isShowing) return@runOnUiThread
                    st.text = if (items.isEmpty()) "Folder khali hai." else "${items.size} items"
                    lv.adapter = ArrayAdapter(a, android.R.layout.simple_list_item_1, items.map { if (it.isDir) "[Folder] ${it.name}" else "${it.name} (${fmtSz(it.size)})" })
                    lv.setOnItemClickListener { _, _, pos, _ ->
                        val e = items[pos]; dlg.dismiss()
                        if (e.isDir) openTb(a, e.path, rawCk, onPlay, onLogin) else fetchTbFile(a, e, host, jt, ck, onPlay)
                    }
                }
            } catch (e: Exception) { a.runOnUiThread { st.text = "Error: ${e.message}" } }
        }
    }

    private fun fetchTbFile(a: Activity, e: Entry, host: String, jt: String, ck: String, onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit) {
        Toast.makeText(a, "Stream link nikal raha hai...", Toast.LENGTH_SHORT).show()
        thread {
            try {
                val (k, m) = CloudResolver.detectMedia(e.name)
                var streamUrl = ""; var mime = m
                if (k == "video") {
                    for (q in listOf("M3U8_AUTO_720", "M3U8_AUTO_480", "M3U8_AUTO_360")) {
                        val sUrl = "$host/api/streaming?app_id=250528&web=1&channel=dubox&clienttype=0&jsToken=${URLEncoder.encode(jt, "UTF-8")}&path=${URLEncoder.encode(e.path, "UTF-8")}&type=$q"
                        val (_, m3) = getWithCookies(sUrl, ck, "$host/main")
                        if (m3.contains("#EXTM3U")) { streamUrl = sUrl; mime = "application/vnd.apple.mpegurl"; break }
                    }
                }
                if (streamUrl.isBlank()) {
                    var dl = e.dlink
                    if (dl.isBlank()) {
                        val metaUrl = "$host/api/filemetas?app_id=250528&web=1&channel=dubox&clienttype=0&jsToken=${URLEncoder.encode(jt, "UTF-8")}&dlink=1&target=${URLEncoder.encode("[\"${e.path}\"]", "UTF-8")}"
                        val (_, txt) = getWithCookies(metaUrl, ck, "$host/main")
                        val info = JSONObject(txt).optJSONArray("info")
                        if (info != null && info.length() > 0) dl = info.getJSONObject(0).optString("dlink", "")
                    }
                    streamUrl = dl
                }
                if (streamUrl.isBlank()) { a.runOnUiThread { Toast.makeText(a, "Stream link nahi mila, dobara login karein.", Toast.LENGTH_LONG).show() }; return@thread }
                a.runOnUiThread {
                    AlertDialog.Builder(a).setTitle(e.name).setMessage("Kahan chalana hai?")
                        .setPositiveButton("Play on Phone") { _, _ -> onPlay(e.name, streamUrl, ck, "$host/main", "", k, mime, false) }
                        .setNeutralButton("Cast to TV") { _, _ -> onPlay(e.name, streamUrl, ck, "$host/main", "", k, mime, true) }
                        .setNegativeButton("Cancel", null).show()
                }
            } catch (ex: Exception) { a.runOnUiThread { Toast.makeText(a, "Error: ${ex.message}", Toast.LENGTH_LONG).show() } }
        }
    }

    fun openWebDavPrompt(a: Activity, onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit) {
        val p = a.getSharedPreferences("webdav_prefs", Context.MODE_PRIVATE)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(44, 20, 44, 8) }
        val eU = EditText(a).apply { hint = "https://webdav.pcloud.com/"; setText(p.getString("u", "")) }
        val eN = EditText(a).apply { hint = "Email / Username"; setText(p.getString("n", "")) }
        val eP = EditText(a).apply { hint = "Password"; setText(p.getString("p", "")) }
        listOf(eU, eN, eP).forEach { box.addView(it) }
        AlertDialog.Builder(a).setTitle("WebDAV / pCloud Login").setView(box).setPositiveButton("Open") { _, _ ->
            val u = eU.text.toString().trim().let { if (it.endsWith("/")) it else "$it/" }
            val n = eN.text.toString().trim(); val pw = eP.text.toString()
            if (!u.startsWith("http")) { Toast.makeText(a, "Sahi https:// URL dalein", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
            p.edit().putString("u", u).putString("n", n).putString("p", pw).apply()
            val auth = if (n.isNotBlank()) "Basic " + Base64.encodeToString("$n:$pw".toByteArray(), Base64.NO_WRAP) else ""
            browseDav(a, u, auth, onPlay)
        }.setNegativeButton("Cancel", null).show()
    }

    private fun browseDav(a: Activity, dirUrl: String, auth: String, onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit) {
        val st = TextView(a).apply { text = "Loading WebDAV..."; setPadding(36, 20, 36, 12) }
        val lv = ListView(a); val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(st); addView(lv) }
        val dlg = AlertDialog.Builder(a).setTitle("WebDAV Browser").setView(box).setNegativeButton("Close", null).show()
        thread {
            try {
                val u = URL(dirUrl); val https = u.protocol.equals("https", true); val port = if (u.port > 0) u.port else if (https) 443 else 80
                val s: Socket = if (https) SSLSocketFactory.getDefault().createSocket(u.host, port) else Socket(u.host, port)
                s.soTimeout = 15000
                val xml = s.use { sk ->
                    val req = "PROPFIND ${if (u.file.isNullOrBlank()) "/" else u.file} HTTP/1.1\r\nHost: ${u.host}\r\nDepth: 1\r\nUser-Agent: $UA\r\n${if (auth.isNotBlank()) "Authorization: $auth\r\n" else ""}Content-Length: 0\r\nConnection: close\r\n\r\n"
                    sk.getOutputStream().write(req.toByteArray()); sk.getOutputStream().flush()
                    BufferedReader(InputStreamReader(sk.getInputStream())).use { it.readText() }.substringAfter("\r\n\r\n")
                }
                val bp = u.path.trimEnd('/'); val list = mutableListOf<Entry>()
                Regex("<(?:[a-zA-Z0-9_-]+:)?href>([^<]+)</(?:[a-zA-Z0-9_-]+:)?href>", RegexOption.IGNORE_CASE).findAll(xml).map { it.groupValues[1].trim() }.distinct().forEach { h ->
                    val full = URL(u, h).toString(); val norm = URL(full).path.trimEnd('/')
                    if (norm != bp) {
                        val nm = try { URLDecoder.decode(norm.substringAfterLast('/'), "UTF-8") } catch (_: Exception) { norm.substringAfterLast('/') }
                        if (nm.isNotBlank()) list.add(Entry(nm, full, h.endsWith("/")))
                    }
                }
                a.runOnUiThread {
                    if (!dlg.isShowing) return@runOnUiThread
                    st.text = if (list.isEmpty()) "Khali folder" else "${list.size} items"
                    lv.adapter = ArrayAdapter(a, android.R.layout.simple_list_item_1, list.map { if (it.isDir) "[Folder] ${it.name}" else it.name })
                    lv.setOnItemClickListener { _, _, pos, _ ->
                        val e = list[pos]; dlg.dismiss()
                        if (e.isDir) browseDav(a, if (e.path.endsWith("/")) e.path else "${e.path}/", auth, onPlay)
                        else {
                            val (k, m) = CloudResolver.detectMedia(e.name)
                            AlertDialog.Builder(a).setTitle(e.name)
                                .setPositiveButton("Play on Phone") { _, _ -> onPlay(e.name, e.path, "", "", auth, k, m, false) }
                                .setNeutralButton("Cast to TV") { _, _ -> onPlay(e.name, e.path, "", "", auth, k, m, true) }
                                .setNegativeButton("Cancel", null).show()
                        }
                    }
                }
            } catch (ex: Exception) { a.runOnUiThread { st.text = "WebDAV error: ${ex.message}" } }
        }
    }

    private fun fmtSz(b: Long) = if (b <= 0) "" else if (b >= 1073741824) String.format(java.util.Locale.US, "%.2f GB", b / 1073741824.0) else String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
}
})
