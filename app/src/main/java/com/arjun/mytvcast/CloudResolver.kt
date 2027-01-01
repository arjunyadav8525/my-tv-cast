package com.arjun.mytvcast

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.regex.Pattern

object CloudResolver {

    data class ResolvedMedia(
        val streamUrl: String,
        val title: String,
        val cookie: String? = null,
        val userAgent: String = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0.0.0 Mobile Safari/537.36"
    )

    fun resolve(rawInput: String, sourceType: String, optionalCookie: String = ""): ResolvedMedia {
        val input = rawInput.trim()
        return when (sourceType) {
            "GDRIVE" -> resolveGoogleDrive(input)
            "TERABOX" -> resolveTeraBox(input, optionalCookie)
            "DROPBOX" -> ResolvedMedia(
                streamUrl = when {
                    input.contains("dl=0") -> input.replace("dl=0", "dl=1")
                    !input.contains("dl=1") -> "$input${if (input.contains("?")) "&" else "?"}dl=1"
                    else -> input
                },
                title = "Dropbox Video"
            )
            "ONEDRIVE" -> ResolvedMedia(
                streamUrl = if (input.contains("download=1")) input
                else "$input${if (input.contains("?")) "&" else "?"}download=1",
                title = "OneDrive Video"
            )
            "WEBDAV" -> ResolvedMedia(streamUrl = input, title = "WebDAV Video")
            else -> ResolvedMedia(streamUrl = input, title = "Stream Video")
        }
    }

    private fun resolveGoogleDrive(url: String): ResolvedMedia {
        val fileId = extractDriveFileId(url)
            ?: throw IllegalArgumentException("Google Drive File ID nahi mila.")
        val base = "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"
        val conn = (URL(base).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true; connectTimeout = 15000; readTimeout = 15000
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        val cType = conn.contentType ?: ""
        if (!cType.contains("text/html", ignoreCase = true)) {
            val finalUrl = conn.url.toString(); conn.disconnect()
            return ResolvedMedia(finalUrl, "GDrive ($fileId)")
        }
        val html = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        conn.disconnect()
        val confirm = findRegex(html, "name=\"confirm\"\\s+value=\"([^\"]+)\"")
            ?: findRegex(html, "confirm=([0-9A-Za-z_\\-]+)") ?: "t"
        val uuid = findRegex(html, "name=\"uuid\"\\s+value=\"([^\"]+)\"")
        val at = findRegex(html, "name=\"at\"\\s+value=\"([^\"]+)\"")
        val extra = (if (uuid != null) "&uuid=$uuid" else "") + (if (at != null) "&at=$at" else "")
        return ResolvedMedia(
            "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=$confirm$extra",
            "GDrive ($fileId)"
        )
    }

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
        if (!url.contains("/s/")) {
            return ResolvedMedia(url, "TeraBox Direct", cookie.ifBlank { null })
        }
        val shortUrl = url.substringAfter("/s/").substringBefore("?").substringBefore("/")
        val apiUrl = "https://www.1024terabox.com/share/list?app_id=250528&shorturl=$shortUrl&root=1"
        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 15000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
        }
        val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        conn.disconnect()
        val json = JSONObject(body)
        val list = json.optJSONArray("list")
            ?: throw IllegalStateException("TeraBox video nahi mili. Cookie (ndus=...) daalkar try karein.")
        val first = list.getJSONObject(0)
        val dlink = first.optString("dlink")
        if (dlink.isBlank()) throw IllegalStateException("TeraBox dlink khali hai. Cookie check karein.")
        val name = first.optString("server_filename", "TeraBox Video")
        return ResolvedMedia(dlink, name, cookie.ifBlank { null })
    }
}
