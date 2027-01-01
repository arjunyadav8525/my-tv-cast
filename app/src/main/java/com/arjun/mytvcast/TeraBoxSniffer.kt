package com.arjun.mytvcast

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.view.WindowManager
import android.webkit.*
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

object TeraBoxSniffer {
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    @SuppressLint("SetJavaScriptEnabled")
    fun sniff(
        activity: Activity,
        rawUrl: String,
        savedCookie: String,
        onCaptured: (title: String, streamUrl: String, cookie: String, referer: String, ua: String, mime: String) -> Unit
    ) {
        val captured = AtomicBoolean(false)
        val closed = AtomicBoolean(false)
        val checked = ConcurrentHashMap.newKeySet<String>()
        var pageTitle = "TeraBox Video"

        val cleanUrl = when {
            rawUrl.contains("/s/") -> {
                val id = rawUrl.substringAfter("/s/").substringBefore("?").substringBefore("/").trim()
                "https://www.1024terabox.com/s/$id"
            }
            rawUrl.startsWith("http") -> rawUrl
            else -> "https://www.1024terabox.com/s/$rawUrl"
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (savedCookie.isNotBlank()) {
            val ck = if (savedCookie.contains("=")) savedCookie else "ndus=$savedCookie"
            listOf("https://www.1024terabox.com", "https://1024terabox.com", "https://dm.1024terabox.com", "https://www.terabox.com").forEach {
                cm.setCookie(it, ck)
            }
            cm.flush()
        }

        val status = TextView(activity).apply {
            text = "Page load ho raha hai (0%)... Video dikhte hi Play dabayein."
            setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(24, 16, 24, 16)
            textSize = 13f
        }
        val hPx = (activity.resources.displayMetrics.heightPixels * 0.62).toInt()
        val wv = WebView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, hPx)
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.userAgentString = UA
            cm.setAcceptThirdPartyCookies(this, true)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(wv)
        }

        var dlg: AlertDialog? = null
        fun closeSniffer() {
            if (!closed.compareAndSet(false, true)) return
            try { wv.stopLoading(); wv.loadUrl("about:blank"); wv.destroy() } catch (_: Exception) {}
            try { dlg?.dismiss() } catch (_: Exception) {}
        }

        fun collectCk(u: String, fallback: String): String {
            val jar = linkedMapOf<String, String>()
            fun add(s: String?) {
                s?.split(";")?.forEach { p ->
                    val i = p.indexOf('=')
                    if (i > 0) jar[p.substring(0, i).trim()] = p.substring(i + 1).trim()
                }
            }
            add(savedCookie)
            add(fallback)
            listOf(u, "https://www.1024terabox.com", "https://dm.1024terabox.com", "https://www.terabox.com").forEach {
                try { add(cm.getCookie(it)) } catch (_: Exception) {}
            }
            return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun verifyCandidate(u: String, ck: String, ref: String, ua: String) {
            if (captured.get() || closed.get() || !checked.add(u)) return
            thread {
                try {
                    var cur = u
                    repeat(6) {
                        if (captured.get() || closed.get()) return@thread
                        val c = (URL(cur).openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = false
                            connectTimeout = 8000; readTimeout = 8000
                            setRequestProperty("User-Agent", ua)
                            setRequestProperty("Referer", ref)
                            setRequestProperty("Range", "bytes=0-511")
                            if (ck.isNotBlank()) setRequestProperty("Cookie", ck)
                        }
                        val code = c.responseCode
                        val loc = c.getHeaderField("Location")
                        if (code in listOf(301, 302, 303, 307, 308) && !loc.isNullOrBlank()) {
                            c.disconnect()
                            cur = URL(URL(cur), loc).toString()
                            return@repeat
                        }
                        val ct = c.contentType?.lowercase() ?: ""
                        val cr = c.getHeaderField("Content-Range") ?: ""
                        val totalBytes = cr.substringAfter("/", "").toLongOrNull() ?: c.contentLengthLong
                        val sample = ByteArray(512)
                        val readN = if (code in listOf(200, 206)) c.inputStream.use { it.read(sample) }.coerceAtLeast(0) else 0
                        c.disconnect()
                        if (readN <= 0) return@thread

                        val headStr = String(sample, 0, readN, Charsets.UTF_8).trimStart()
                        val isJpeg = readN >= 3 && (sample[0].toInt() and 0xFF) == 0xFF && (sample[1].toInt() and 0xFF) == 0xD8
                        val isPng = readN >= 4 && (sample[0].toInt() and 0xFF) == 0x89 && sample[1].toInt() == 0x50
                        val isHtmlOrJson = headStr.startsWith("<") || headStr.startsWith("{") || headStr.startsWith("[")
                        if (isJpeg || isPng || ct.startsWith("image/") || ct.contains("text/html") || ct.contains("json")) return@thread

                        val confirmedMime = when {
                            headStr.contains("#EXTM3U") || ct.contains("mpegurl") -> "application/vnd.apple.mpegurl"
                            ct.startsWith("video/") -> ct.substringBefore(";")
                            !isHtmlOrJson && (totalBytes > 500_000L || cur.contains(".mp4", true) || cur.contains(".mkv", true)) -> "video/mp4"
                            else -> null
                        }
                        if (confirmedMime != null && captured.compareAndSet(false, true)) {
                            activity.runOnUiThread {
                                Toast.makeText(activity, "Asli video stream mil gayi!", Toast.LENGTH_SHORT).show()
                                closeSniffer()
                                onCaptured(pageTitle, cur, ck, ref, ua, confirmedMime)
                            }
                        }
                        return@thread
                    }
                } catch (_: Exception) {}
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!closed.get() && !captured.get()) {
                    status.text = if (newProgress < 100) "Page load ho raha hai ($newProgress%)..." else "Page ready hai. Video par Play button dabayein."
                }
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase() ?: ""
                return scheme != "http" && scheme != "https"
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val t = view?.title?.trim()
                if (!t.isNullOrBlank() && !t.contains("TeraBox", true)) pageTitle = t
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                if (!u.startsWith("http")) return null
                val ul = u.lowercase()
                val bad = listOf(".js", ".css", ".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg", ".ico", ".woff", ".ttf", ".ts", "thumb", "avatar", "poster", "banner", "google", "analytics")
                if (bad.any { ul.contains(it) }) return null

                val maybeStream = ul.contains(".m3u8") ||
                    ul.contains("/share/streaming") ||
                    ul.contains("/api/streaming") ||
                    ul.contains("type=m3u8") ||
                    ul.contains(".mp4") ||
                    ul.contains(".mkv") ||
                    ((ul.contains("d.1024tera") || ul.contains("data.1024tera") || ul.contains("d.terabox") || ul.contains("data.terabox") || ul.contains("d.nephobox")) && (ul.contains("/file/") || ul.contains("sign=")))

                if (maybeStream && !captured.get()) {
                    val hdrs = request.requestHeaders ?: emptyMap()
                    val ck = collectCk(u, hdrs["Cookie"] ?: "")
                    val ref = hdrs["Referer"] ?: "https://www.1024terabox.com/"
                    val ua = hdrs["User-Agent"] ?: UA
                    verifyCandidate(u, ck, ref, ua)
                }
                return null
            }
        }

        dlg = AlertDialog.Builder(activity)
            .setTitle("TeraBox Smart Sniffer")
            .setView(box)
            .setNeutralButton("Reload", null)
            .setNegativeButton("Cancel") { _, _ -> closeSniffer() }
            .setOnCancelListener { closeSniffer() }
            .create()
        dlg?.setOnShowListener {
            dlg?.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            dlg?.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { wv.reload() }
        }
        dlg?.show()
        wv.loadUrl(cleanUrl)
    }
}
