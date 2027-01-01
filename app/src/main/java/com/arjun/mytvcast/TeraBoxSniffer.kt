package com.arjun.mytvcast

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.webkit.*
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

object TeraBoxSniffer {
    private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    @SuppressLint("SetJavaScriptEnabled")
    fun sniff(
        activity: Activity,
        rawUrl: String,
        savedCookie: String,
        onCaptured: (title: String, streamUrl: String, cookie: String, referer: String, ua: String, mime: String) -> Unit
    ) {
        val captured = AtomicBoolean(false)
        var pageTitle = "TeraBox Video"
        val cleanUrl = if (rawUrl.contains("/s/")) {
            val id = rawUrl.substringAfter("/s/").substringBefore("?").substringBefore("/").trim()
            "https://www.1024terabox.com/sharing/link?surl=${if (id.startsWith("1") && id.length > 5) id.substring(1) else id}"
        } else rawUrl

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (savedCookie.isNotBlank()) {
            val ck = if (savedCookie.contains("=")) savedCookie else "ndus=$savedCookie"
            listOf("https://www.1024terabox.com", "https://dm.1024terabox.com", "https://terabox.com").forEach { cm.setCookie(it, ck) }
            cm.flush()
        }

        val status = TextView(activity).apply {
            text = "Smart Sniffer chalu hai... TeraBox Play dabate hi HD video khud pakad lega."
            setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(28, 18, 28, 18)
            textSize = 13f
        }
        val wv = WebView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (activity.resources.displayMetrics.heightPixels * 0.62).toInt()
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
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
            try { wv.stopLoading(); wv.loadUrl("about:blank"); wv.destroy() } catch (_: Exception) {}
            try { dlg?.dismiss() } catch (_: Exception) {}
        }

        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val t = view?.title?.trim()
                if (!t.isNullOrBlank() && !t.contains("TeraBox", true)) pageTitle = t
                view?.evaluateJavascript(
                    "(function(){var b=document.querySelector('.vjs-big-play-button,.play-btn,[class*=play-icon],video');if(b){b.click();}})();",
                    null
                )
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                val ul = u.lowercase()
                if (ul.endsWith(".js") || ul.endsWith(".css") || ul.endsWith(".png") || ul.endsWith(".jpg") || ul.endsWith(".webp") || ul.endsWith(".svg") || ul.endsWith(".ts") || ul.contains("google") || ul.contains("ads")) {
                    return null
                }
                val isM3u8 = ul.contains(".m3u8") || ul.contains("/share/streaming") || ul.contains("type=m3u8")
                val isVid = ul.contains(".mp4") || ul.contains(".mkv") || ul.contains("d.1024tera") || ul.contains("data.1024tera") || ul.contains("teraboxcdn") || (ul.contains("/file/") && ul.contains("sign="))
                if ((isM3u8 || isVid) && captured.compareAndSet(false, true)) {
                    val hdrs = request.requestHeaders ?: emptyMap()
                    val ck = cm.getCookie(u) ?: cm.getCookie("https://www.1024terabox.com") ?: hdrs["Cookie"] ?: savedCookie
                    val ref = hdrs["Referer"] ?: "https://www.1024terabox.com/"
                    val ua = hdrs["User-Agent"] ?: UA
                    val mime = if (isM3u8) "application/vnd.apple.mpegurl" else "video/mp4"
                    activity.runOnUiThread {
                        Toast.makeText(activity, "TeraBox stream mil gayi! Play ho raha hai...", Toast.LENGTH_SHORT).show()
                        closeSniffer()
                        onCaptured(pageTitle, u, ck, ref, ua, mime)
                    }
                }
                return null
            }
        }

        dlg = AlertDialog.Builder(activity)
            .setTitle("TeraBox Smart Sniffer")
            .setView(box)
            .setNeutralButton("Reload") { _, _ -> wv.reload() }
            .setNegativeButton("Cancel") { _, _ -> closeSniffer() }
            .setOnCancelListener { closeSniffer() }
            .show()

        wv.loadUrl(cleanUrl)
    }
}
