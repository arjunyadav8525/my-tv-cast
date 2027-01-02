package com.arjun.mytvcast
import android.webkit.CookieManager

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.regex.Pattern

object CloudResolver {
    private val gdriveCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, ResolvedMedia>>()
    @Volatile var gdriveAccessToken: String? = null
    const val DEFAULT_TB_NDUS = "ndus=Yzop_L9peHuite5eQAl71w4rDsAG3d4AgynPM0W0"

    fun detectMedia(nameOrUrl: String, contentType: String = ""): Pair<String, String> {
        val lowUrl = nameOrUrl.lowercase(); val lowCt = contentType.lowercase()
        if (lowUrl.contains(".m3u8") || lowUrl.contains("/share/streaming") || lowCt.contains("mpegurl")) return "video" to "application/vnd.apple.mpegurl"
        val ct = contentType.substringBefore(";").trim().lowercase()
        if (ct.startsWith("image/")) return "image" to ct
        if (ct.startsWith("audio/")) return "audio" to ct
        val low = nameOrUrl.substringBefore("?").lowercase()
        return when {
            low.endsWith(".jpg") || low.endsWith(".jpeg") -> "image" to "image/jpeg"
            low.endsWith(".png") -> "image" to "image/png"
            low.endsWith(".webp") -> "image" to "image/webp"
            low.endsWith(".gif") -> "image" to "image/gif"
            low.endsWith(".mp3") -> "audio" to "audio/mpeg"
            low.endsWith(".m4a") || low.endsWith(".aac") -> "audio" to "audio/mp4"
            low.endsWith(".wav") -> "audio" to "audio/wav"
            low.endsWith(".ogg") || low.endsWith(".flac") -> "audio" to "audio/ogg"
            else -> "video" to "video/mp4"
        }
    }

    data class ResolvedMedia(
        val streamUrl: String,
        val title: String,
        val cookie: String? = null,
        val userAgent: String = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0.0.0 Mobile Safari/537.36",
        val mediaKind: String = "video",
        val mimeType: String = "video/mp4"
    )

    fun resolve(rawInput: String, sourceType: String, optionalCookie: String = ""): ResolvedMedia {
        val input = rawInput.trim()
        return when (sourceType) {
            "GDRIVE" -> resolveGoogleDrive(input)
            "TERABOX" -> resolveTeraBox(input, optionalCookie)
            "DROPBOX" -> ResolvedMedia(
                streamUrl = when {
                    input.contains("raw=1") || input.contains("dl=1") -> input
                    input.contains("dl=0") -> input.replace("dl=0", "dl=1")
                    else -> "$input${if (input.contains("?")) "&" else "?"}dl=1"
                },
                title = "Dropbox Video", cookie = getWebCookies(listOf("https://www.dropbox.com","https://dl.dropboxusercontent.com"))
            )
            "ONEDRIVE" -> ResolvedMedia(
                streamUrl = if (input.contains("download=1")) input
                else "$input${if (input.contains("?")) "&" else "?"}download=1",
                title = "OneDrive Video", cookie = getWebCookies(listOf("https://onedrive.live.com","https://1drv.ms","https://login.live.com"))
            )
            "WEBDAV" -> ResolvedMedia(streamUrl = input, title = "WebDAV Video")
            else -> { val (k, m) = detectMedia(input); ResolvedMedia(input, "Stream Media", mediaKind = k, mimeType = m) }
        }
    }

    private fun resolveGoogleDrive(url: String): ResolvedMedia {
        val fileId = extractDriveFileId(url)
            ?: throw IllegalArgumentException("Google Drive File ID nahi mila.")
        gdriveCache[fileId]?.let { (ts, m) -> if (System.currentTimeMillis() - ts < 900_000L) return m }
        val gdriveUa = "Mozilla/5.0"
        val gCk = getWebCookies(listOf("https://drive.google.com","https://drive.usercontent.google.com","https://docs.google.com"))
        val base = "https://drive.usercontent.google.com/download?id=${enc(fileId)}&export=download&confirm=t"
        val conn = (URL(base).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", gdriveUa)
            setRequestProperty("Accept-Encoding", "identity")
            if (!gCk.isNullOrBlank()) setRequestProperty("Cookie", gCk)
            gdriveAccessToken?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Authorization", "Bearer $it") }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Google Drive error HTTP $code (file private, deleted ya quota full ho sakta hai).")
            }
            val finalUrl = conn.url.toString()
            if (finalUrl.contains("accounts.google.com", ignoreCase = true)) {
                throw IllegalStateException("Google Drive file private hai. Access ko 'Anyone with the link' karein.")
            }
            val setCookies = conn.headerFields.entries
                .firstOrNull { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                ?.value
                ?.mapNotNull { it.substringBefore(";").trim().takeIf { p -> p.contains("=") } }
                ?.joinToString("; ")
                ?.ifBlank { null }

            val cType = conn.contentType ?: ""
            if (!cType.contains("text/html", ignoreCase = true)) {
                val (k, m) = detectMedia(finalUrl, cType)
                val mCk = listOfNotNull(gCk, setCookies).joinToString("; ").ifBlank { null }
                val rm = ResolvedMedia(finalUrl, "GDrive ($fileId)", mCk, gdriveUa, k, m)
                gdriveCache[fileId] = System.currentTimeMillis() to rm
                return rm
            }

            val html = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            if (html.contains("accounts.google.com", ignoreCase = true) && html.contains("ServiceLogin", ignoreCase = true)) {
                throw IllegalStateException("Google Drive login maang raha hai. Access 'Anyone with the link' karein.")
            }
            if (html.contains("Quota exceeded", ignoreCase = true) ||
                html.contains("too many users have viewed or downloaded", ignoreCase = true)
            ) {
                throw IllegalStateException("Google Drive quota limit hit hua (fallback/login try karein).")
            }

            val confirm = findRegex(html, "name=\"confirm\"\\s+value=\"([^\"]+)\"")
                ?: findRegex(html, "confirm=([0-9A-Za-z_\\-]+)") ?: "t"
            val uuid = findRegex(html, "name=\"uuid\"\\s+value=\"([^\"]+)\"")
            val at = findRegex(html, "name=\"at\"\\s+value=\"([^\"]+)\"")
            val extra = (if (uuid != null) "&uuid=${enc(uuid)}" else "") +
                (if (at != null) "&at=${enc(at)}" else "")
            val rm = ResolvedMedia(
                "https://drive.usercontent.google.com/download?id=${enc(fileId)}&export=download&confirm=${enc(confirm)}$extra",
                "GDrive ($fileId)",
                cookie = listOfNotNull(gCk, setCookies).joinToString("; ").ifBlank { null },
                userAgent = gdriveUa
            )
            gdriveCache[fileId] = System.currentTimeMillis() to rm
            return rm
        } finally {
            conn.disconnect()
        }
    }

    fun clearCache() { gdriveCache.clear() }
    fun getWebCookies(domains: List<String>): String? {
        val jar = linkedMapOf<String, String>()
        try {
            val cm = CookieManager.getInstance()
            domains.forEach { d -> cm.getCookie(d)?.split(";")?.forEach { kv ->
                val i = kv.indexOf("="); if (i > 0) jar[kv.substring(0,i).trim()] = kv.substring(i+1).trim()
            }}
        } catch (_: Exception) {}
        return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }.ifBlank { null }
    }
    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun findRegex(text: String, regex: String): String? {
        val m = Pattern.compile(regex).matcher(text)
        return if (m.find()) m.group(1) else null
    }

    private fun extractDriveFileId(url: String): String? {
        val patterns = listOf(
            "/file/d/([a-zA-Z0-9_-]+)",
            "id=([a-zA-Z0-9_-]+)",
            "/d/([a-zA-Z0-9_-]+)"
        )
        for (p in patterns) findRegex(url, p)?.let { return it }
        return if (url.matches(Regex("^[a-zA-Z0-9_-]{20,}$"))) url else null
    }

    private fun mergeWebViewCookies(rawCk: String): String {
        val jar = linkedMapOf<String, String>()
        fun add(s: String?) {
            s?.split(";")?.forEach { p ->
                val i = p.indexOf('=')
                if (i > 0) {
                    val k = p.substring(0, i).trim(); val v = p.substring(i + 1).trim()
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

    private fun resolveTeraBox(url: String, cookie: String): ResolvedMedia {
        val fullUserCk = mergeWebViewCookies(cookie)
        val tries = listOf(fullUserCk, DEFAULT_TB_NDUS).filter { it.isNotBlank() }.distinct()
        var lastErr: Exception? = null
        for (ck in tries) {
            try { return fetchTeraBox(url, ck) } catch (e: Exception) { lastErr = e }
        }
        throw IllegalStateException("TB_SNIFF_NEEDED: ${lastErr?.message ?: "Direct API blocked"}")
    }

    private fun httpGet(u: String, ck: String, ua: String, ref: String, timeoutMs: Int = 12000): String {
        val c = (URL(u).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true; connectTimeout = timeoutMs; readTimeout = timeoutMs
            setRequestProperty("User-Agent", ua); setRequestProperty("Accept-Encoding", "identity")
            if (!gCk.isNullOrBlank()) setRequestProperty("Cookie", gCk)
            gdriveAccessToken?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Authorization", "Bearer $it") }
            setRequestProperty("Referer", ref)
            if (ck.isNotBlank()) setRequestProperty("Cookie", ck)
        }
        return try {
            val code = c.responseCode
            val st = if (code in 200..299) c.inputStream else c.errorStream
            val txt = st?.let { BufferedReader(InputStreamReader(it)).use { r -> r.readText() } } ?: ""
            if (code !in 200..299) throw IllegalStateException("TeraBox HTTP $code")
            txt
        } finally { c.disconnect() }
    }

    private fun isDlinkAlive(dlink: String, ck: String, ua: String, ref: String): Boolean {
        return try {
            var cur = dlink
            repeat(6) {
                val c = (URL(cur).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false; connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("User-Agent", ua); setRequestProperty("Referer", ref)
                    setRequestProperty("Range", "bytes=0-1023")
                    if (ck.isNotBlank()) setRequestProperty("Cookie", ck)
                }
                val code = c.responseCode
                val ct = c.contentType?.lowercase() ?: ""
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (code in listOf(301, 302, 303, 307, 308) && !loc.isNullOrBlank()) {
                    cur = URL(URL(cur), loc).toString()
                } else {
                    return code in listOf(200, 206) && !ct.contains("text/html") && !ct.contains("application/json")
                }
            }
            false
        } catch (_: Exception) { false }
    }

    private fun fetchTeraBox(url: String, cookie: String): ResolvedMedia {
        val tbUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
        val tc = cookie.trim()
        val ck = when { tc.isBlank() -> ""; tc.contains("=") -> tc; else -> "ndus=$tc" }
        val surl = when {
            url.contains("/s/") -> url.substringAfter("/s/").substringBefore("?").substringBefore("/").trim()
            url.contains("surl=") -> url.substringAfter("surl=").substringBefore("&").trim()
            else -> return ResolvedMedia(url, "TeraBox Direct", ck.ifBlank { null }, tbUa)
        }
        val short = if (surl.startsWith("1") && surl.length > 5) surl.substring(1) else surl
        val host = "https://www.1024terabox.com"
        val ref = "$host/sharing/link?surl=${enc(short)}"
        val html = httpGet("$host/s/${enc(surl)}", ck, tbUa, ref)
        val jt = findRegex(html, "fn%28%22([A-Fa-f0-9]+)%22%29")
            ?: findRegex(html, "\"jsToken\"\\s*:\\s*\"([^\"]+)\"") ?: ""

        var json = JSONObject(httpGet("$host/api/shorturlinfo?app_id=250528&web=1&channel=dubox&clienttype=0&jsToken=${enc(jt)}&shorturl=${enc(surl)}&root=1", ck, tbUa, ref))
        var list = json.optJSONArray("list")
        if (list == null || list.length() == 0) {
            json = JSONObject(httpGet("$host/share/list?app_id=250528&web=1&channel=dubox&clienttype=0&jsToken=${enc(jt)}&shorturl=${enc(short)}&root=1", ck, tbUa, ref))
            list = json.optJSONArray("list")
        }
        if (list == null || list.length() == 0) throw IllegalStateException("TB_SNIFF_NEEDED")

        val shareId = json.optString("shareid").ifBlank { json.optString("share_id") }
        val uk = json.optString("uk")
        val sign = json.optString("sign")
        val ts = json.optString("timestamp")

        var chosen: JSONObject? = null
        var firstDir: String? = null
        for (i in 0 until list.length()) {
            val it = list.optJSONObject(i) ?: continue
            if (it.optInt("isdir", 0) == 0) { chosen = it; break }
            if (firstDir == null) firstDir = it.optString("path")
        }
        if (chosen == null && !firstDir.isNullOrBlank()) {
            val sub = JSONObject(httpGet("$host/share/list?app_id=250528&web=1&channel=dubox&clienttype=0&jsToken=${enc(jt)}&shorturl=${enc(short)}&dir=${enc(firstDir)}&root=0", ck, tbUa, ref))
            val subList = sub.optJSONArray("list")
            if (subList != null) {
                for (i in 0 until subList.length()) {
                    val it = subList.optJSONObject(i) ?: continue
                    if (it.optInt("isdir", 0) == 0) { chosen = it; break }
                }
            }
        }
        val fileObj = chosen ?: throw IllegalStateException("TB_SNIFF_NEEDED")
        val name = fileObj.optString("server_filename", "TeraBox Video")
        val fsId = fileObj.optString("fs_id")

        // 1. Try Full Video dlink FIRST (bypasses 30-second M3U8 preview limit)
        val dlink = fileObj.optString("dlink")
        if (dlink.isNotBlank() && isDlinkAlive(dlink, ck, tbUa, ref)) {
            val (k, m) = detectMedia(name)
            return ResolvedMedia(dlink, "[MP4] " + name, ck.ifBlank { null }, tbUa, k, m)
        }

        // 2. Fallback to HLS M3U8 Stream only if direct dlink is unavailable
        if (shareId.isNotBlank() && uk.isNotBlank() && sign.isNotBlank() && ts.isNotBlank() && fsId.isNotBlank()) {
            for (q in listOf("M3U8_AUTO_720", "M3U8_AUTO_480", "M3U8_AUTO_360")) {
                val m3u8Url = "$host/share/streaming?uk=$uk&shareid=$shareId&type=$q&fid=$fsId&sign=$sign&timestamp=$ts&jsToken=${enc(jt)}&esl=1&isplayer=1&ehps=1&clienttype=0&app_id=250528&web=1&channel=dubox"
                try {
                    val m3 = httpGet(m3u8Url, ck, tbUa, ref, 10000)
                    if (m3.contains("#EXTM3U")) {
                        return ResolvedMedia(m3u8Url, "[M3U8] " + name, ck.ifBlank { null }, tbUa, "video", "application/vnd.apple.mpegurl")
                    }
                } catch (_: Exception) {}
            }
        }
        throw IllegalStateException("TB_SNIFF_NEEDED")
    }
}
