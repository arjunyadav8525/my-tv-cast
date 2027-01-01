package com.arjun.mytvcast

import android.app.*
import android.content.Context
import android.graphics.Color
import android.util.Base64
import android.widget.*
import org.json.*
import java.io.*
import java.net.*
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

object CloudBrowser {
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

    private fun openTb(a: Activity, dir: String, rawCk: String, onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit, onLogin: () -> Unit) {
        val ck = rawCk.trim().let { if (it.isBlank()) "" else if (it.contains("=")) it else "ndus=$it" }
        if (ck.isBlank()) {
            AlertDialog.Builder(a).setTitle("TeraBox Login").setMessage("Folders dekhne ke liye TeraBox login karein (koi API key nahi lagegi).")
                .setPositiveButton("Login TeraBox") { _, _ -> onLogin() }.setNegativeButton("Cancel", null).show(); return
        }
        val st = TextView(a).apply { text = "Loading $dir..."; setPadding(36, 20, 36, 12); setTextColor(Color.parseColor("#38BDF8")) }
        val lv = ListView(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(st); addView(lv) }
        val dlg = AlertDialog.Builder(a).setTitle("TeraBox: $dir").setView(box).setNeutralButton("Login Again") { _, _ -> onLogin() }.setNegativeButton("Close", null).show()
        thread {
            try {
                val u = "https://www.1024terabox.com/api/list?dir=${URLEncoder.encode(dir, "UTF-8")}&order=name&desc=0&num=100&page=1&web=1&channel=dubox&clienttype=0"
                val c = (URL(u).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 20000; setRequestProperty("Cookie", ck); setRequestProperty("User-Agent", UA); setRequestProperty("Referer", "https://www.1024terabox.com/main") }
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                if (j.optInt("errno", -1) != 0) { a.runOnUiThread { st.text = "Session expire/error. Dobara login karein." }; return@thread }
                val arr = j.optJSONArray("list") ?: JSONArray(); val items = mutableListOf<Entry>()
                if (dir != "/") items.add(Entry(".. (Back)", dir.substringBeforeLast("/", "").ifBlank { "/" }, true))
                for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); items.add(Entry(o.optString("server_filename", "File"), o.optString("path", ""), o.optInt("isdir", 0) == 1, o.optLong("size", 0), o.optString("dlink", ""))) }
                a.runOnUiThread {
                    if (!dlg.isShowing) return@runOnUiThread
                    st.text = if (items.isEmpty()) "Folder khali hai." else "${items.size} items"
                    lv.adapter = ArrayAdapter(a, android.R.layout.simple_list_item_1, items.map { if (it.isDir) "[Folder] ${it.name}" else "${it.name} (${fmtSz(it.size)})" })
                    lv.setOnItemClickListener { _, _, pos, _ ->
                        val e = items[pos]; dlg.dismiss()
                        if (e.isDir) openTb(a, e.path, ck, onPlay, onLogin) else fetchTbFile(a, e, ck, onPlay)
                    }
                }
            } catch (e: Exception) { a.runOnUiThread { st.text = "Error: ${e.message}" } }
        }
    }

    private fun fetchTbFile(a: Activity, e: Entry, ck: String, onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit) {
        Toast.makeText(a, "Link nikal raha hai...", Toast.LENGTH_SHORT).show()
        thread {
            try {
                var dl = e.dlink
                if (dl.isBlank()) {
                    val u = "https://www.1024terabox.com/api/filemetas?dlink=1&target=${URLEncoder.encode("[\"${e.path}\"]", "UTF-8")}"
                    val c = (URL(u).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 20000; setRequestProperty("Cookie", ck); setRequestProperty("User-Agent", UA); setRequestProperty("Referer", "https://www.1024terabox.com/main") }
                    val info = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("info")
                    if (info != null && info.length() > 0) dl = info.getJSONObject(0).optString("dlink", "")
                }
                if (dl.isBlank()) { a.runOnUiThread { Toast.makeText(a, "Direct link nahi mila, dobara login karein.", Toast.LENGTH_LONG).show() }; return@thread }
                val (k, m) = CloudResolver.detectMedia(e.name)
                a.runOnUiThread {
                    AlertDialog.Builder(a).setTitle(e.name).setMessage("Kahan chalana hai?")
                        .setPositiveButton("Play on Phone") { _, _ -> onPlay(e.name, dl, ck, "https://www.1024terabox.com/", "", k, m, false) }
                        .setNeutralButton("Cast to TV") { _, _ -> onPlay(e.name, dl, ck, "https://www.1024terabox.com/", "", k, m, true) }
                        .setNegativeButton("Cancel", null).show()
                }
            } catch (ex: Exception) { a.runOnUiThread { Toast.makeText(a, "Error: ${ex.message}", Toast.LENGTH_LONG).show() } }
        }
    }

    private fun openWebDavPrompt(a: Activity, onPlay: (String, String, String, String, String, String, String, Boolean) -> Unit) {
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
                    val req = "PROPFIND ${if (u.file.isNullOrBlank()) "/" else u.file} HTTP/1.1\r\nHost: ${u.host}\r\nDepth: 1\r\nUser-Agent:$UA\r\n${if (auth.isNotBlank()) "Authorization: $auth\r\n" else ""}Content-Length: 0\r\nConnection: close\r\n\r\n"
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
