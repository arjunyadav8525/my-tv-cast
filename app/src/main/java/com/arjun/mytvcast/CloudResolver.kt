package com.arjun.mytvcast

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.regex.Pattern

object CloudResolver {
    const val DEFAULT_TB_NDUS = "ndus=Yzop_L9peHuite5eQAl71w4rDsAG3d4AgynPM0W0"

    fun detectMedia(nameOrUrl: String, contentType: String = ""): Pair<String, String> {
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
                title = "Dropbox Video"
            )
            "ONEDRIVE" -> ResolvedMedia(
                streamUrl = if (input.contains("download=1")) input
                else "$input${if (input.contains("?")) "&" else "?"}download=1",
                title = "OneDrive Video"
            )
            "WEBDAV" -> ResolvedMedia(streamUrl = input, title = "WebDAV Video")
            else -> { val (k, m) = detectMedia(input); ResolvedMedia(input, "Stream Media", mediaKind = k, mimeType = m) }
        }
    }

    private fun resolveGoogleDrive(url: String): ResolvedMedia {
        val fileId = extractDriveFileId(url)
            ?: throw IllegalArgumentException("Google Drive File ID nahi mila.")
        val gdriveUa = "Mozilla/5.0"
        val base = "https://drive.usercontent.google.com/download?id=${enc(fileId)}&export=download&confirm=t"
        val conn = (URL(base).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", gdriveUa)
            setRequestProperty("Accept-Encoding", "identity")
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
                return ResolvedMedia(finalUrl, "GDrive ($fileId)", setCookies, gdriveUa, k, m)
            }

            val html = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            if (html.contains("accounts.google.com", ignoreCase = true) && html.contains("ServiceLogin", ignoreCase = true)) {
                throw IllegalStateException("Google Drive login maang raha hai. Access 'Anyone with the link' karein.")
            }
            if (html.contains("Quota exceeded", ignoreCase = true) ||
                html.contains("too many users have viewed or downloaded", ignoreCase = true)
            ) {
                throw IllegalStateException("Google Drive download quota full hai. Baad mein try karein.")
            }

            val confirm = findRegex(html, "name=\"confirm\"\\s+value=\"([^\"]+)\"")
                ?: findRegex(html, "confirm=([0-9A-Za-z_\\-]+)") ?: "t"
            val uuid = findRegex(html, "name=\"uuid\"\\s+value=\"([^\"]+)\"")
            val at = findRegex(html, "name=\"at\"\\s+value=\"([^\"]+)\"")
            val extra = (if (uuid != null) "&uuid=${enc(uuid)}" else "") +
                (if (at != null) "&at=${enc(at)}" else "")
            return ResolvedMedia(
                "https://drive.usercontent.google.com/download?id=${enc(fileId)}&export=download&confirm=${enc(confirm)}$extra",
                "GDrive ($fileId)",
                cookie = setCookies,
                userAgent = gdriveUa
            )
        } finally {
            conn.disconnect()
        }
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

    private fun resolveTeraBox(url: String, cookie: String): ResolvedMedia {
        val c = cookie.trim()
        val userCk = when { c.isBlank() -> ""; c.contains("=") -> c; else -> "ndus=$c" }
        if (userCk.isNotBlank() && userCk != DEFAULT_TB_NDUS) {
            try { return fetchTeraBox(url, userCk) } catch (_: Exception) {}
        }
        return fetchTeraBox(url, DEFAULT_TB_NDUS)
    }

    private fun fetchTeraBox(url: String, cookie: String): ResolvedMedia {
        val tbUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
        val trimmedCookie = cookie.trim()
        val formattedCookie = when {
            trimmedCookie.isBlank() -> ""
            trimmedCookie.contains("=") -> trimmedCookie
            else -> "ndus=$trimmedCookie"
        }
        if (!url.contains("/s/")) {
            return ResolvedMedia(url, "TeraBox Direct", formattedCookie.ifBlank { null }, tbUa)
        }
        val shortUrl = url.substringAfter("/s/").substringBefore("?").substringBefore("/").trim()
        val apiUrl = "https://www.1024terabox.com/share/list?app_id=250528&shorturl=${enc(shortUrl)}&root=1"
        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", tbUa)
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Referer", "https://www.1024terabox.com/")
            if (formattedCookie.isNotBlank()) setRequestProperty("Cookie", formattedCookie)
        }
        val body = try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it)).use { r -> r.readText() } } ?: ""
            if (code !in 200..299) {
                throw IllegalStateException("TeraBox API error HTTP $code.")
            }
            text
        } finally {
            conn.disconnect()
        }
        val json = JSONObject(body)
        val errno = json.optInt("errno", 0)
        val list = json.optJSONArray("list")
        if (list == null || list.length() == 0) {
            throw IllegalStateException("TeraBox video nahi mili (errno=$errno). Sahi ndus cookie daalkar try karein.")
        }
        var chosen: JSONObject? = null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optInt("isdir", 0) == 0 && item.optString("dlink").isNotBlank()) {
                chosen = item
                break
            }
        }
        val first = chosen ?: list.getJSONObject(0)
        val dlink = first.optString("dlink")
        if (dlink.isBlank()) {
            if (first.optInt("isdir", 0) == 1) {
                throw IllegalStateException("Yeh TeraBox folder link hai. Video file ka direct share link dalein.")
            }
            throw IllegalStateException("TeraBox dlink khali hai (errno=$errno). Cookie (ndus=...) check karein.")
        }
        val name = first.optString("server_filename", "TeraBox Video")
        val (k, m) = detectMedia(name)
        return ResolvedMedia(dlink, name, formattedCookie.ifBlank { null }, tbUa, k, m)
    }
}
