package com.arjun.mytvcast

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.*
import java.net.*
import java.util.LinkedHashMap
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class LocalProxyServer(private val port: Int = 8999) {
    @Volatile var running: Boolean = false
    private var serverSocket: ServerSocket? = null
    private var pool = Executors.newCachedThreadPool()
    private val mediaVersion = AtomicInteger(1)
    private val cmdSeq = AtomicLong(0L)

    @Volatile var currentTitle: String = ""
    @Volatile var currentMediaKind: String = "video"
    @Volatile var currentMimeType: String = "video/mp4"
    @Volatile var targetReferer: String? = null
    @Volatile var targetAuthHeader: String? = null
    @Volatile var targetUrl: String? = null
    @Volatile var targetCookie: String? = null
    @Volatile var targetUserAgent: String =
        "Mozilla/5.0 (Linux; Android 13; CPH2481) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    @Volatile var localUri: Uri? = null
    @Volatile var contentResolver: ContentResolver? = null

    @Volatile var pairCode: String = "203"
    @Volatile var paired: Boolean = false
    @Volatile var lastCmd: String = ""
    @Volatile var lastCmdArg: String = ""
    @Volatile var tvPosSec: Long = 0L
    @Volatile var tvDurSec: Long = 0L
    @Volatile var tvPaused: Boolean = true
    @Volatile var tvVol: Int = 100
    @Volatile var tvMuted: Boolean = false
    @Volatile var tvState: String = "idle"
    @Volatile var lastTvSeenMs: Long = 0L

    fun markUpdated() {
        tvPosSec = 0L; tvDurSec = 0L; tvPaused = false; tvState = "loading"
        mediaVersion.incrementAndGet()
    }
    fun sendBrowserCommand(cmd: String, arg: String = "") {
        lastCmd = cmd; lastCmdArg = arg
        if (cmd == "rewind") tvPosSec = 0L
        if (cmd == "stop") { tvState = "idle"; tvPaused = true }
        cmdSeq.incrementAndGet()
    }
    fun isBrowserReceiverOnline(): Boolean =
        (System.currentTimeMillis() - lastTvSeenMs) < 6000L

    fun start(): String {
        if (running && serverSocket?.isClosed == false) return getTvUrl()
        if (pool.isShutdown) pool = Executors.newCachedThreadPool()
        pairCode = (Random().nextInt(900) + 100).toString()
        running = true
        try {
            serverSocket = ServerSocket().apply {
                reuseAddress = true; bind(InetSocketAddress("0.0.0.0", port))
            }
            pool.execute {
                while (running) {
                    val s = try { serverSocket?.accept() } catch (_: Exception) { null } ?: break
                    pool.execute { handleClient(s) }
                }
            }
        } catch (_: Exception) { running = false }
        return getTvUrl()
    }
    fun getTvUrl(): String = "http://${getLanIp()}:$port/${getMediaPath()}"
    fun getBrowserUrl(): String = "http://${getLanIp()}:$port/tv"
    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        try { pool.shutdownNow() } catch (_: Exception) {}
    }
    private fun getMediaPath(): String {
        val m = currentMimeType.lowercase(); val u = (targetUrl ?: "").lowercase()
        if (currentMediaKind == "image" || m.startsWith("image/")) {
            return if (m.contains("png") || u.contains(".png")) "media.png" else "media.jpg"
        }
        if (currentMediaKind == "audio" || m.startsWith("audio/")) {
            return if (m.contains("m4a") || m.contains("mp4")) "media.m4a" else "media.mp3"
        }
        if (m.contains("mpegurl") || u.contains(".m3u8") || u.contains("/share/streaming")) return "stream.m3u8"
        return when {
            m.contains("webm") -> "media.webm"
            m.contains("matroska") || u.contains(".mkv") -> "media.mkv"
            else -> "media.mp4"
        }
    }
    private fun autoReferer(url: String): String? {
        targetReferer?.takeIf { it.isNotBlank() }?.let { return it }
        val l = url.lowercase()
        return when {
            l.contains("1024terabox") -> "https://1024terabox.com/"
            l.contains("terabox") || l.contains("4funbox") || l.contains("nephobox") ||
                l.contains("mirrobox") || l.contains("freeterabox") -> "https://www.terabox.com/"
            l.contains("drive.google") || l.contains("googleusercontent") -> "https://drive.google.com/"
            l.contains("onedrive") || l.contains("1drv") || l.contains("sharepoint") -> "https://onedrive.live.com/"
            l.contains("dropbox") -> "https://www.dropbox.com/"
            else -> try { val u = URL(url); "${u.protocol}://${u.host}/" } catch (_: Exception) { null }
        }
    }
    private fun mergeCookies(base: String?, scs: List<String>?): String? {
        val map = LinkedHashMap<String, String>()
        base?.split(";")?.forEach { p ->
            val i = p.indexOf('='); if (i > 0) map[p.substring(0, i).trim()] = p.substring(i + 1).trim()
        }
        scs?.forEach { s ->
            val f = s.substringBefore(";").trim(); val i = f.indexOf('=')
            if (i > 0) map[f.substring(0, i).trim()] = f.substring(i + 1).trim()
        }
        return if (map.isEmpty()) null else map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }
    private fun buildConn(url: String, method: String, range: String?, ck: String?): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false; c.requestMethod = method
        c.connectTimeout = 15000; c.readTimeout = 20000; c.useCaches = false
        c.setRequestProperty("User-Agent", targetUserAgent.ifBlank { "Mozilla/5.0" })
        c.setRequestProperty("Accept", "*/*"); c.setRequestProperty("Accept-Encoding", "identity")
        c.setRequestProperty("Connection", "close")
        autoReferer(url)?.let { c.setRequestProperty("Referer", it) }
        targetAuthHeader?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Authorization", it) }
        val useCk = ck ?: targetCookie
        if (!useCk.isNullOrBlank()) c.setRequestProperty("Cookie", useCk)
        if (!range.isNullOrBlank()) c.setRequestProperty("Range", range)
        return c
    }
    private fun openOnce(startUrl: String, method: String, range: String?): HttpURLConnection {
        var cur = startUrl; var ck = targetCookie; var n = 0
        while (n < 10) {
            val c = buildConn(cur, method, range, ck); val code = c.responseCode
            val sc = c.headerFields.filterKeys { it.equals("Set-Cookie", true) }.values.flatten()
            if (sc.isNotEmpty()) ck = mergeCookies(ck, sc)
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location"); c.disconnect()
                if (loc.isNullOrBlank()) return c
                cur = URL(URL(cur), loc).toString(); n++; continue
            }
            return c
        }
        return buildConn(cur, method, range, ck)
    }
    private fun openWithRedirects(u: String, m: String, r: String?): HttpURLConnection {
        val c = openOnce(u, m, r)
        try { if (m == "HEAD" && c.responseCode >= 400) { c.disconnect(); return openOnce(u, "GET", "bytes=0-0") } }
        catch (_: Exception) { if (m == "HEAD") try { return openOnce(u, "GET", "bytes=0-0") } catch (_: Exception) {} }
        return c
    }
    private fun openRetry(u: String, r: String?, tries: Int): HttpURLConnection? {
        for (i in 1..tries) {
            if (!running) return null
            try {
                val c = openWithRedirects(u, "GET", r); val code = c.responseCode
                if (code in 200..299 || code == 416) return c
                c.disconnect()
            } catch (_: Exception) {}
            if (i < tries) try { Thread.sleep(250L * i) } catch (_: Exception) {}
        }
        return null
    }
    private fun dlnaHdrs(mime: String): String {
        val img = mime.startsWith("image/")
        val mode = if (img) "Interactive" else "Streaming"
        val feat = if (img) "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000"
        else "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        return "transferMode.dlna.org: $mode\r\ncontentFeatures.dlna.org: $feat\r\n"
    }
    private fun crTotal(h: String?): Long {
        val m = Regex("bytes\\s+\\d+-\\d+/(\\d+)").find(h ?: return -1L) ?: return -1L
        return m.groupValues[1].toLongOrNull() ?: -1L
    }
    private fun parseRange(h: String?, total: Long): Pair<Long, Long>? {
        val m = Regex("bytes=(\\d*)-(\\d*)").find(h?.trim() ?: return null) ?: return null
        val sS = m.groupValues[1]; val eS = m.groupValues[2]
        if (sS.isEmpty() && eS.isEmpty()) return null
        if (sS.isEmpty()) {
            val suf = eS.toLongOrNull() ?: return null
            return if (total <= 0L) null else Pair(Math.max(0L, total - suf), total - 1L)
        }
        val st = sS.toLongOrNull() ?: return null
        if (total > 0L && st >= total) return null
        val en = if (eS.isEmpty()) (if (total > 0L) total - 1L else -1L)
        else { val r = eS.toLongOrNull() ?: return null; if (total > 0L) Math.min(r, total - 1L) else r }
        return if (en >= 0L && en < st) null else Pair(st, en)
    }
    private fun inferMime(url: String, up: String?): String {
        val u = (up ?: "").substringBefore(";").trim().lowercase(); val l = url.lowercase()
        if (u.contains("mpegurl") || l.contains(".m3u8") || l.contains("/share/streaming")) return "application/vnd.apple.mpegurl"
        if (u.isNotEmpty() && !u.contains("octet-stream")) return u
        val cur = currentMimeType.substringBefore(";").trim().lowercase()
        if (cur.isNotEmpty() && !cur.contains("octet-stream")) return cur
        return when {
            l.contains(".webm") -> "video/webm"; l.contains(".mkv") -> "video/x-matroska"
            l.contains(".ts") -> "video/mp2t"; l.contains(".mp3") -> "audio/mpeg"
            l.contains(".png") -> "image/png"; l.contains(".jpg") -> "image/jpeg"; else -> "video/mp4"
        }
    }
    private fun readLine(ins: InputStream): String? {
        val b = ByteArrayOutputStream(128)
        while (true) {
            val c = ins.read(); if (c == -1) return if (b.size() == 0) null else b.toString("ISO-8859-1")
            if (c == '\n'.code) break; if (c != '\r'.code) b.write(c); if (b.size() > 16384) break
        }
        return b.toString("ISO-8859-1")
    }
    private fun qParam(q: String, k: String): String? = q.split("&").firstNotNullOfOrNull { p ->
        val i = p.indexOf('='); if (i > 0 && p.substring(0, i) == k)
            try { URLDecoder.decode(p.substring(i + 1), "UTF-8") } catch (_: Exception) { p.substring(i + 1) }
        else null
    }
    private fun escJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
    private fun rewriteM3u8(body: String, baseUrl: String, host: String): String {
        val base = URL(baseUrl); val px = "http://$host/p?u="; val rx = Regex("URI=\"([^\"]+)\"")
        return body.split("\n").joinToString("\n") { raw ->
            val l = raw.trimEnd('\r'); val t = l.trim()
            when {
                t.isEmpty() -> ""
                t.startsWith("#") -> rx.replace(l) { m ->
                    val a = try { URL(base, m.groupValues[1]).toString() } catch (_: Exception) { m.groupValues[1] }
                    "URI=\"$px${URLEncoder.encode(a, "UTF-8")}\""
                }
                else -> "$px${URLEncoder.encode(try { URL(base, t).toString() } catch (_: Exception) { t }, "UTF-8")}"
            }
        }
    }
    private fun handleLocalFile(uri: Uri, res: ContentResolver, out: OutputStream, isHead: Boolean, rh: String?) {
        var total = -1L
        try { res.openAssetFileDescriptor(uri, "r")?.use { if (it.length >= 0L) total = it.length } } catch (_: Exception) {}
        if (total < 0L) try {
            res.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { val i = c.getColumnIndex(OpenableColumns.SIZE); if (i >= 0) total = c.getLong(i) }
            }
        } catch (_: Exception) {}
        val mime = try { res.getType(uri) ?: currentMimeType.ifBlank { "video/mp4" } } catch (_: Exception) { "video/mp4" }
        val p = if (!rh.isNullOrBlank()) parseRange(rh, total) else null
        if (!rh.isNullOrBlank() && total > 0L && p == null) {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush(); return
        }
        val st = p?.first ?: 0L; val en = p?.second ?: if (total > 0L) total - 1L else -1L
        val sb = StringBuilder("HTTP/1.1 ${if (p != null) "206 Partial Content" else "200 OK"}\r\n")
        sb.append("Content-Type: $mime\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n").append(dlnaHdrs(mime))
        if (p != null && en >= st && total > 0L) sb.append("Content-Range: bytes $st-$en/$total\r\nContent-Length: ${en - st + 1L}\r\n")
        else if (total >= 0L) sb.append("Content-Length: $total\r\n")
        sb.append("Connection: close\r\n\r\n"); out.write(sb.toString().toByteArray()); out.flush()
        if (isHead) return
        res.openInputStream(uri)?.use { ins ->
            var sk = st; val sb2 = ByteArray(16384)
            while (sk > 0L) { val d = ins.skip(sk); if (d > 0) sk -= d else { val r = ins.read(sb2, 0, Math.min(16384L, sk).toInt()); if (r <= 0) break; sk -= r } }
            val buf = ByteArray(65536); var left = if (p != null && en >= st) en - st + 1L else Long.MAX_VALUE
            while (running && left > 0L) {
                val n = ins.read(buf, 0, Math.min(65536L, left).toInt()); if (n <= 0) break
                out.write(buf, 0, n); if (left != Long.MAX_VALUE) left -= n
            }
            out.flush()
        }
    }
    private fun handleRemote(remote: String, host: String, isHead: Boolean, rh: String?, out: OutputStream) {
        val cp = remote.substringBefore('?').lowercase(); val lr = remote.lowercase()
        if (isHead) {
            val c = openWithRedirects(remote, "HEAD", null)
            try {
                val code = c.responseCode; val mime = inferMime(c.url?.toString() ?: remote, c.contentType)
                val cl = crTotal(c.getHeaderField("Content-Range")).let { if (it > 0) it else (c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L) }
                val sb = StringBuilder("HTTP/1.1 ${if (code in 200..299) "200 OK" else "$code Error"}\r\n")
                sb.append("Content-Type: $mime\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n").append(dlnaHdrs(mime))
                if (cl >= 0L) sb.append("Content-Length: $cl\r\n")
                out.write(sb.append("Connection: close\r\n\r\n").toString().toByteArray()); out.flush()
            } finally { c.disconnect() }; return
        }
        if (cp.endsWith(".m3u8") || lr.contains("/share/streaming")) {
            val c = openRetry(remote, null, 3) ?: run { sendErr(out, 502, "Bad Gateway"); return }
            try {
                val code = c.responseCode; if (code !in 200..299) { sendErr(out, code, "Error"); return }
                val bis = BufferedInputStream(c.inputStream, 65536); bis.mark(64)
                val pk = ByteArray(32); val pn = bis.read(pk).coerceAtLeast(0); bis.reset()
                if (String(pk, 0, pn, Charsets.UTF_8).trimStart().startsWith("#EXTM3U")) {
                    val b = rewriteM3u8(bis.bufferedReader(Charsets.UTF_8).use { it.readText() }, c.url?.toString() ?: remote, host).toByteArray(Charsets.UTF_8)
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl; charset=utf-8\r\nContent-Length: ${b.size}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(b); out.flush(); return
                }
                val cl = c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: ${c.contentType ?: "application/octet-stream"}\r\nAccess-Control-Allow-Origin: *\r\n" + (if (cl >= 0L) "Content-Length: $cl\r\n" else "") + "Connection: close\r\n\r\n").toByteArray())
                val buf = ByteArray(65536); while (running) { val n = bis.read(buf); if (n <= 0) break; out.write(buf, 0, n) }; out.flush(); return
            } finally { c.disconnect() }
        }
        val chunkBytes = 2L * 1024L * 1024L
        val rr = if (!rh.isNullOrBlank()) parseRange(rh, -1L) else null
        val startPos = rr?.first ?: 0L; val reqEnd = rr?.second ?: -1L
        val fEnd = if (reqEnd >= startPos) Math.min(startPos + chunkBytes - 1L, reqEnd) else (startPos + chunkBytes - 1L)
        val first = openRetry(remote, "bytes=$startPos-$fEnd", 3) ?: run { sendErr(out, 502, "Bad Gateway"); return }
        val fc = first.responseCode
        if (fc == 416) { first.disconnect(); out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */*\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
        if (fc !in 200..299) { first.disconnect(); sendErr(out, fc, "Error"); return }
        val fUrl = first.url?.toString() ?: remote; val mime = inferMime(fUrl, first.contentType)
        val tot = crTotal(first.getHeaderField("Content-Range"))
        if (fc != 206) {
            try {
                val cl = first.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                val sb = StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nAccept-Ranges: none\r\nAccess-Control-Allow-Origin: *\r\n").append(dlnaHdrs(mime))
                if (cl >= 0L) sb.append("Content-Length: $cl\r\n")
                out.write(sb.append("Connection: close\r\n\r\n").toString().toByteArray()); out.flush()
                val buf = ByteArray(65536); first.inputStream.use { i -> while (running) { val n = i.read(buf); if (n <= 0) break; out.write(buf, 0, n) } }; out.flush()
            } finally { first.disconnect() }; return
        }
        val finalEnd = when { reqEnd >= startPos && tot > 0L -> Math.min(reqEnd, tot - 1L); reqEnd >= startPos -> reqEnd; tot > 0L -> tot - 1L; else -> -1L }
        val s206 = !rh.isNullOrBlank()
        val sb = StringBuilder("HTTP/1.1 ${if (s206) "206 Partial Content" else "200 OK"}\r\nContent-Type: $mime\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n").append(dlnaHdrs(mime))
        if (finalEnd >= startPos && tot > 0L) {
            if (s206) sb.append("Content-Range: bytes $startPos-$finalEnd/$tot\r\n")
            sb.append("Content-Length: ${finalEnd - startPos + 1L}\r\n")
        }
        out.write(sb.append("Connection: close\r\n\r\n").toString().toByteArray()); out.flush()
        var pos = startPos; var cur: HttpURLConnection? = first; var stalls = 0; val buf = ByteArray(65536)
        while (running && (finalEnd < 0L || pos <= finalEnd)) {
            val cEnd = if (finalEnd >= 0L) Math.min(pos + chunkBytes - 1L, finalEnd) else (pos + chunkBytes - 1L)
            val c = cur ?: openRetry(fUrl, "bytes=$pos-$cEnd", 4) ?: openRetry(remote, "bytes=$pos-$cEnd", 2); cur = null
            if (c == null) break
            var read = 0L; val exp = cEnd - pos + 1L
            try {
                val cc = c.responseCode; if (cc == 416) break
                if (cc !in 200..299 || (pos > 0L && cc != 206)) { stalls++; if (stalls >= 4) break; Thread.sleep(300L * stalls); continue }
                var fl = 0L
                c.inputStream.use { i ->
                    while (running && read < exp) {
                        val n = i.read(buf, 0, Math.min(65536L, exp - read).toInt()); if (n <= 0) break
                        out.write(buf, 0, n); pos += n; read += n; fl += n; if (fl >= 262144) { out.flush(); fl = 0L }
                    }
                }
                out.flush()
            } catch (_: Exception) { try { out.flush() } catch (_: Exception) { c.disconnect(); break } } finally { c.disconnect() }
            if (read > 0L) { stalls = 0; if (finalEnd < 0L && read < exp) break } else { stalls++; if (stalls >= 4) break; try { Thread.sleep(300L * stalls) } catch (_: Exception) {} }
        }
        try { out.flush() } catch (_: Exception) {}
    }
    private fun handleClient(socket: Socket) {
        var sent = false
        try {
            socket.tcpNoDelay = true; socket.sendBufferSize = 262144; socket.soTimeout = 15000
            val ins = socket.getInputStream(); val rl = readLine(ins) ?: return
            val parts = rl.split(" "); if (parts.size < 2) return
            val m = parts[0].uppercase(); val tgt = parts[1]; val hdrs = LinkedHashMap<String, String>()
            while (true) { val h = readLine(ins) ?: break; if (h.isEmpty()) break; val i = h.indexOf(':'); if (i > 0) hdrs[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim() }
            socket.soTimeout = 0; val out = BufferedOutputStream(socket.getOutputStream(), 65536)
            if (m == "OPTIONS") { sent = true; out.write("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET,HEAD,OPTIONS\r\nAccess-Control-Allow-Headers: Range\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
            val qi = tgt.indexOf('?'); val path = if (qi >= 0) tgt.substring(0, qi) else tgt; val q = if (qi >= 0) tgt.substring(qi + 1) else ""
            val host = hdrs["host"] ?: "${getLanIp()}:$port"; val rh = hdrs["range"]
            if (path == "/" || path == "/tv") { lastTvSeenMs = System.currentTimeMillis(); sent = true; sendText(out, "text/html; charset=utf-8", TV_HTML); return }
            if (path == "/api/status") {
                if (qParam(q, "tv") == "1") lastTvSeenMs = System.currentTimeMillis()
                sent = true; val has = (localUri != null && contentResolver != null) || !targetUrl.isNullOrBlank()
                sendText(out, "application/json; charset=utf-8", "{\"has\":$has,\"v\":${mediaVersion.get()},\"t\":\"${escJson(currentTitle)}\",\"k\":\"${escJson(currentMediaKind)}\",\"u\":\"/${getMediaPath()}\",\"code\":\"$pairCode\",\"paired\":$paired,\"host\":\"${escJson(host)}\",\"cs\":${cmdSeq.get()},\"cmd\":\"${escJson(lastCmd)}\",\"ca\":\"${escJson(lastCmdArg)}\",\"pos\":$tvPosSec,\"dur\":$tvDurSec,\"paused\":$tvPaused,\"vol\":$tvVol,\"muted\":$tvMuted,\"st\":\"${escJson(tvState)}\"}")
                return
            }
            if (path == "/api/pair") {
                sent = true; val ok = qParam(q, "auto") == "1" || qParam(q, "code")?.trim() == pairCode
                if (ok) { paired = true; lastTvSeenMs = System.currentTimeMillis() }
                sendText(out, "application/json; charset=utf-8", "{\"ok\":$ok,\"paired\":$paired,\"code\":\"$pairCode\"}"); return
            }
            if (path == "/api/cmd") {
                sent = true; qParam(q, "c")?.trim()?.takeIf { it.isNotEmpty() }?.let { sendBrowserCommand(it, qParam(q, "a")?.trim() ?: "") }
                sendText(out, "application/json; charset=utf-8", "{\"ok\":true,\"cs\":${cmdSeq.get()}}"); return
            }
            if (path == "/api/report") {
                sent = true; lastTvSeenMs = System.currentTimeMillis()
                qParam(q, "p")?.toDoubleOrNull()?.let { tvPosSec = Math.max(0L, it.toLong()) }
                qParam(q, "d")?.toDoubleOrNull()?.let { tvDurSec = Math.max(0L, it.toLong()) }
                qParam(q, "paused")?.let { tvPaused = (it == "1" || it.equals("true", true)) }
                qParam(q, "v")?.toIntOrNull()?.let { tvVol = it.coerceIn(0, 100) }
                qParam(q, "m")?.let { tvMuted = (it == "1" || it.equals("true", true)) }
                qParam(q, "s")?.takeIf { it.isNotBlank() }?.let { tvState = it }
                sendText(out, "application/json; charset=utf-8", "{\"ok\":true}"); return
            }
            if (path == "/favicon.ico") { sent = true; out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
            val lUri = localUri; val lRes = contentResolver
            if (path != "/p" && lUri != null && lRes != null) { sent = true; handleLocalFile(lUri, lRes, out, m == "HEAD", rh); return }
            val rem = if (path == "/p" && tgt.contains("?")) (qParam(q, "u") ?: qParam(q, "url")) else targetUrl
            if (rem.isNullOrBlank()) { sent = true; sendErr(out, 404, "No Active Media"); return }
            sent = true; handleRemote(rem, host, m == "HEAD", rh, out)
        } catch (_: Exception) { if (!sent) try { sendErr(socket.getOutputStream(), 500, "Proxy Error") } catch (_: Exception) {} }
        finally { try { socket.close() } catch (_: Exception) {} }
    }
    private fun sendErr(out: OutputStream, code: Int, msg: String) {
        val b = msg.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 $code $msg\r\nContent-Type: text/plain\r\nContent-Length: ${b.size}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(b); out.flush()
    }
    private fun sendText(out: OutputStream, ct: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 200 OK\r\nContent-Type: $ct\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(b); out.flush()
    }
    private fun getLanIp(): String {
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs.hasMoreElements()) {
                val i = ifs.nextElement(); if (!i.isUp || i.isLoopback) continue
                val addrs = i.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) return ip
                    }
                }
            }
        } catch (_: Exception) {}
        return "127.0.0.1"
    }
    companion object {
        private const val TV_HTML = """<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>My Cloud File Receiver</title><style>
*{box-sizing:border-box;margin:0;padding:0;-webkit-tap-highlight-color:transparent;}
html,body{width:100%;height:100%;overflow:hidden;background:#05070b;color:#f8fafc;
  font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,Arial,sans-serif;}
body.light{background:#edf2f7;color:#0f172a;}
.bg{position:fixed;inset:0;pointer-events:none;z-index:0;
  background:radial-gradient(circle at 24% 44%,rgba(245,158,11,.18),transparent 42%),
  radial-gradient(circle at 75% 42%,rgba(14,165,233,.14),transparent 46%);}
.wrap{position:relative;z-index:1;width:100%;height:100%;display:flex;
  flex-direction:column;justify-content:space-between;padding:22px 42px 18px;}
.top{display:flex;justify-content:space-between;align-items:center;}
.brand{display:flex;align-items:center;gap:10px;font-size:15px;font-weight:700;}
.dot{width:10px;height:10px;border-radius:50%;background:#10b981;
  box-shadow:0 0 12px #10b981;animation:pu 1.8s infinite;}
.dot.wait{background:#38bdf8;box-shadow:0 0 12px #38bdf8;}
.fs{background:rgba(30,41,59,.85);color:#e2e8f0;padding:8px 16px;
  border:1px solid rgba(148,163,184,.3);border-radius:999px;font-size:12px;cursor:pointer;}
body.light .fs{background:#fff;color:#0f172a;}
button:focus{outline:3px solid #38bdf8;outline-offset:3px;}
.main{flex:1;display:flex;align-items:center;justify-content:center;gap:60px;}
.left{display:flex;flex-direction:column;align-items:center;gap:16px;}
.tvsvg{width:184px;height:148px;filter:drop-shadow(0 0 28px rgba(245,158,11,.35));}
.tpill{display:inline-flex;background:rgba(30,41,59,.9);border-radius:999px;
  border:1px solid rgba(148,163,184,.25);padding:4px;gap:4px;cursor:pointer;}
body.light .tpill{background:#fff;}
.to{width:30px;height:30px;border-radius:50%;display:flex;align-items:center;
  justify-content:center;font-size:15px;opacity:.55;}
body:not(.light) .to.m{background:#2563eb;opacity:1;color:#fff;}
body.light .to.s{background:#f59e0b;opacity:1;color:#fff;}
.right{display:flex;flex-direction:column;align-items:flex-start;max-width:460px;}
.srow{display:flex;align-items:center;gap:14px;margin-bottom:18px;}
.rad{width:28px;height:28px;border-radius:50%;border:2px solid #38bdf8;
  position:relative;flex-shrink:0;animation:sp 1.8s infinite ease-out;}
.rad:after{content:"";position:absolute;inset:7px;border-radius:50%;background:#38bdf8;}
.rad.ok{border-color:#10b981;animation:none;}.rad.ok:after{background:#10b981;}
.stitle{font-size:29px;font-weight:700;line-height:1.2;}
.ssub{font-size:14px;opacity:.72;margin:-8px 0 20px 42px;}
.gold{background:linear-gradient(135deg,#facc15,#f59e0b);color:#111827;border:none;
  border-radius:8px;padding:14px 32px;font-size:14px;font-weight:800;letter-spacing:.6px;
  cursor:pointer;margin-left:42px;text-transform:uppercase;min-width:255px;}
.pnow{display:none;margin:12px 0 0 42px;background:#0ea5e9;color:#fff;border:none;
  border-radius:8px;padding:11px 26px;font-size:14px;font-weight:700;cursor:pointer;}
.bot{display:flex;align-items:flex-end;justify-content:space-between;gap:24px;
  padding-top:10px;border-top:1px solid rgba(148,163,184,.15);}
.il{max-width:430px;}.il h3{font-size:15px;margin-bottom:4px;}
.il p{font-size:12.5px;opacity:.74;line-height:1.45;}
.hlp{margin-top:8px;font-size:12px;font-weight:700;color:#38bdf8;
  text-decoration:underline;cursor:pointer;background:none;border:none;}
.cards{display:flex;gap:12px;}
.card{background:rgba(15,23,42,.88);border:1px solid rgba(148,163,184,.22);
  border-radius:12px;padding:11px 16px;min-width:148px;text-align:center;}
body.light .card{background:#fff;border-color:rgba(15,23,42,.15);}
.lbl{font-size:11px;text-transform:uppercase;letter-spacing:.8px;opacity:.62;}
.val{font-size:19px;font-weight:800;color:#facc15;}.val.ip{font-size:14px;color:#38bdf8;}
.cc{position:fixed;bottom:6px;left:14px;font-size:13px;font-weight:700;opacity:.4;letter-spacing:2px;}
.mod{display:none;position:fixed;inset:0;background:rgba(2,6,23,.84);z-index:50;
  align-items:center;justify-content:center;}.mod.open{display:flex;}
.mb{background:#0f172a;color:#f8fafc;border:1px solid rgba(148,163,184,.28);
  border-radius:16px;padding:22px;width:350px;max-width:92vw;text-align:center;}
.mb h2{font-size:18px;margin-bottom:6px;}.mb p{font-size:13px;opacity:.75;margin-bottom:14px;}
.dg{display:flex;justify-content:center;gap:12px;margin-bottom:14px;}
.db{width:52px;height:58px;border-radius:10px;border:2px solid #334155;background:#020617;
  font-size:26px;font-weight:800;display:flex;align-items:center;justify-content:center;color:#facc15;}
.kp{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin-bottom:12px;}
.k{background:#1e293b;color:#fff;border:1px solid #334155;border-radius:8px;padding:11px 0;font-size:17px;font-weight:700;cursor:pointer;}
.k.ok{background:#0ea5e9;border-color:#0ea5e9;font-size:14px;}.k.dl{background:#334155;font-size:14px;}
.em{color:#f87171;font-size:12px;min-height:18px;margin-bottom:6px;}
#pl{display:none;position:fixed;inset:0;background:#000;z-index:100;align-items:center;justify-content:center;}
#pl.open{display:flex;}#vid{width:100%;height:100%;background:#000;object-fit:contain;}
#imgv{display:none;max-width:100%;max-height:100%;object-fit:contain;}
#aui{display:none;flex-direction:column;align-items:center;gap:14px;text-align:center;}
.hud{position:fixed;top:0;left:0;right:0;padding:14px 22px;display:flex;justify-content:space-between;
  align-items:center;z-index:105;background:linear-gradient(to bottom,rgba(0,0,0,.8),transparent);transition:opacity .3s;}
.hud.hide{opacity:0;pointer-events:none;}.ht{font-size:17px;font-weight:700;color:#fff;max-width:68vw;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;}
.ib{background:rgba(15,23,42,.8);color:#fff;padding:8px 14px;border:1px solid rgba(255,255,255,.3);border-radius:8px;font-size:13px;cursor:pointer;margin-left:8px;}
#tst{display:none;position:fixed;bottom:32px;left:50%;transform:translateX(-50%);background:rgba(15,23,42,.92);color:#fff;padding:10px 20px;border-radius:999px;font-size:14px;border:1px solid rgba(56,189,248,.5);z-index:110;}
#tp{display:none;position:fixed;z-index:115;background:#0ea5e9;color:#fff;border:none;border-radius:999px;padding:16px 36px;font-size:19px;font-weight:800;cursor:pointer;}
@keyframes pu{0%,100%{opacity:1;}50%{opacity:.5;}}
@keyframes sp{0%{transform:scale(.85);opacity:1;}100%{transform:scale(1.35);opacity:0;}}
</style></head><body>
<div class="bg"></div>
<div class="wrap">
  <div class="top">
    <div class="brand"><span class="dot wait" id="tdot"></span><span>My Cloud File Receiver</span></div>
    <button class="fs" onclick="goFs()">Fullscreen TV</button>
  </div>
  <div class="main">
    <div class="left">
      <svg class="tvsvg" viewBox="0 0 220 176" xmlns="http://www.w3.org/2000/svg">
        <defs>
          <linearGradient id="gT" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stop-color="#fde047"/><stop offset="55%" stop-color="#f59e0b"/>
            <stop offset="100%" stop-color="#ea580c"/>
          </linearGradient>
          <linearGradient id="gP" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stop-color="#38bdf8"/><stop offset="100%" stop-color="#2563eb"/>
          </linearGradient>
        </defs>
        <rect x="64" y="138" width="16" height="16" rx="5" fill="#64748b"/>
        <rect x="140" y="138" width="16" height="16" rx="5" fill="#64748b"/>
        <rect x="14" y="20" width="162" height="122" rx="18" fill="url(#gT)" stroke="#fff" stroke-width="5"/>
        <path d="M40 120 A16 16 0 0 1 56 136" fill="none" stroke="#fff" stroke-width="8"/>
        <path d="M40 94 A42 42 0 0 1 82 136" fill="none" stroke="#fff" stroke-width="8"/>
        <path d="M40 66 A70 70 0 0 1 110 136" fill="none" stroke="#fff" stroke-width="8"/>
        <circle cx="46" cy="128" r="6" fill="#fff"/>
        <circle cx="176" cy="64" r="32" fill="url(#gP)" stroke="#fff" stroke-width="5"/>
        <polygon points="168,48 194,64 168,80" fill="#fff"/>
      </svg>
      <button class="tpill" onclick="togTh()">
        <span class="to s">&#9728;</span><span class="to m">&#9790;</span>
      </button>
    </div>
    <div class="right">
      <div class="srow"><div class="rad" id="rad"></div>
        <div class="stitle" id="st">Searching for mobile devices...</div></div>
      <div class="ssub" id="ss">Same Wi-Fi auto-connect is active. Tap Cast in My Cloud File.</div>
      <button class="gold" onclick="opPair()">Enter Connection Code</button>
      <button class="pnow" id="pnow" onclick="resLast()">Play Active Video</button>
    </div>
  </div>
  <div class="bot">
    <div class="il">
      <h3>Ready on your Wi-Fi</h3>
      <p>Open <b>My Cloud File</b> on phone and cast any video. Playback auto-starts from 00:00.</p>
      <button class="hlp" onclick="opHlp()">HOW DO I CONNECT?</button>
    </div>
    <div class="cards">
      <div class="card"><div class="lbl">Pairing Code</div><div class="val" id="cc1">---</div></div>
      <div class="card"><div class="lbl">Phone Server</div><div class="val ip" id="chost">Detecting...</div></div>
    </div>
  </div>
</div>
<div class="cc" id="cc2"></div>
<div class="mod" id="pm"><div class="mb">
  <h2>Enter Connection Code</h2><p>Type the 3-digit pairing code shown on screen.</p>
  <div class="dg"><div class="db" id="d0"></div><div class="db" id="d1"></div><div class="db" id="d2"></div></div>
  <div class="em" id="perr"></div>
  <div class="kp">
    <button class="k" onclick="ad('1')">1</button><button class="k" onclick="ad('2')">2</button><button class="k" onclick="ad('3')">3</button>
    <button class="k" onclick="ad('4')">4</button><button class="k" onclick="ad('5')">5</button><button class="k" onclick="ad('6')">6</button>
    <button class="k" onclick="ad('7')">7</button><button class="k" onclick="ad('8')">8</button><button class="k" onclick="ad('9')">9</button>
    <button class="k dl" onclick="dd()">DEL</button><button class="k" onclick="ad('0')">0</button><button class="k ok" onclick="sc()">OK</button>
  </div>
  <button class="fs" onclick="clPair()">Close</button>
</div></div>
<div class="mod" id="hm"><div class="mb">
  <h2>How to Connect</h2>
  <p>1. Keep phone &amp; Samsung TV on same Wi-Fi.<br><br>2. Open <b>My Cloud File</b> on phone.<br><br>3. Tap Cast on any video &mdash; plays fullscreen automatically.</p>
  <button class="gold" style="margin:0;min-width:140px;" onclick="clHlp()">Got it</button>
</div></div>
<div id="pl">
  <div class="hud" id="hud"><div class="ht" id="ht">Playing...</div>
    <div><button class="ib" onclick="goFs()">Fullscreen</button><button class="ib" onclick="exPl()">Close</button></div>
  </div>
  <video id="vid" playsinline controls preload="auto"></video><img id="imgv" alt="Cast">
  <div id="aui"><div style="font-size:48px;">&#9835;</div><div id="at" style="font-size:22px;font-weight:700;">Audio</div><audio id="aud" controls preload="auto"></audio></div>
  <button id="tp" onclick="fPlay()">&#9654; TAP OK TO PLAY</button><div id="tst"></div>
</div>
<script>
(function(){
  var lv=-1,lcs=-1,au='',ak='video',at='',rc=0,lgt=0,ht=null,stk=0,lpt=-1,cb='';
  function g(i){return document.getElementById(i);}
  var vid=g('vid'),aud=g('aud'),imgv=g('imgv'),aui=g('aui'),pl=g('pl'),hud=g('hud'),tst=g('tst'),tp=g('tp');
  function cm(){return ak==='audio'?aud:vid;}
  window.togTh=function(){document.body.classList.toggle('light');};
  window.goFs=function(){var d=document.documentElement;try{if(d.requestFullscreen)d.requestFullscreen();else if(d.webkitRequestFullscreen)d.webkitRequestFullscreen();else if(vid.webkitEnterFullscreen)vid.webkitEnterFullscreen();}catch(e){}};
  function shHud(){hud.classList.remove('hide');if(ht)clearTimeout(ht);ht=setTimeout(function(){hud.classList.add('hide');},4000);}
  function msg(m,ms){tst.innerText=m;tst.style.display='block';setTimeout(function(){if(tst.innerText===m)tst.style.display='none';},ms||2600);}
  window.opPair=function(){cb='';ud();g('perr').innerText='';g('pm').classList.add('open');};
  window.clPair=function(){g('pm').classList.remove('open');};
  window.opHlp=function(){g('hm').classList.add('open');};
  window.clHlp=function(){g('hm').classList.remove('open');};
  function ud(){for(var i=0;i<3;i++)g('d'+i).innerText=cb.length>i?cb.charAt(i):'';}
  window.ad=function(d){if(cb.length<3){cb+=d;ud();}if(cb.length===3)sc();};
  window.dd=function(){cb=cb.slice(0,-1);ud();g('perr').innerText='';};
  window.sc=function(){
    if(cb.length!==3){g('perr').innerText='Enter 3 digits';return;}
    var x=new XMLHttpRequest();x.open('GET','/api/pair?code='+encodeURIComponent(cb),true);
    x.onreadystatechange=function(){if(x.readyState===4){try{var r=JSON.parse(x.responseText);
      if(r.ok){clPair();g('rad').classList.add('ok');g('tdot').classList.remove('wait');g('st').innerText='Phone Connected!';g('ss').innerText='Ready for auto playback.';}
      else{g('perr').innerText='Wrong code';cb='';ud();}}catch(e){g('perr').innerText='Failed';}}};x.send();
  };
  window.fPlay=function(){tp.style.display='none';var m=cm();try{m.muted=false;m.play();}catch(e){}goFs();};
  window.exPl=function(){try{vid.pause();aud.pause();}catch(e){}pl.classList.remove('open');tp.style.display='none';rep('idle');};
  window.resLast=function(){if(au)goMed(au,ak,at,lv,0);};
  function tPlay(m){try{var p=m.play();if(p&&p.catch)p.catch(function(){tp.style.display='block';});}catch(e){tp.style.display='block';}}
  function goMed(u,k,t,v,ra){
    au=u;ak=k||'video';at=t||'My Cloud File';g('ht').innerText=at;g('pnow').style.display='inline-block';
    pl.classList.add('open');shHud();tp.style.display='none';
    var src=u+(u.indexOf('?')>=0?'&':'?')+'_v='+v+(ra>0?'&_r='+rc:'');
    vid.style.display='none';imgv.style.display='none';aui.style.display='none';
    if(ak==='image'){try{vid.pause();aud.pause();}catch(e){}imgv.style.display='block';imgv.src=src;rep('playing');return;}
    var m=cm();
    if(ak==='audio'){try{vid.pause();}catch(e){}aui.style.display='flex';g('at').innerText=at;}
    else{try{aud.pause();}catch(e){}vid.style.display='block';}
    try{m.pause();m.removeAttribute('src');m.load();m.src=src;m.load();
      if(ra>1){var om=function(){m.removeEventListener('loadedmetadata',om);try{m.currentTime=ra;}catch(e){}tPlay(m);};m.addEventListener('loadedmetadata',om);}
      else{try{m.currentTime=0;}catch(e){}tPlay(m);}}catch(e){}
    goFs();
  }
  function retry(){
    if(!pl.classList.contains('open')||ak==='image'||!au)return;
    if(rc>=6){msg('Stream paused. Tap Play on phone.',4500);rep('error');return;}
    rc++;var m=cm(),s=lgt>0?lgt:(m.currentTime||0);msg('Reconnecting ('+rc+'/6)...',2600);
    setTimeout(function(){if(pl.classList.contains('open'))goMed(au,ak,at,lv,s);},1000*rc);
  }
  function bind(m){
    m.addEventListener('playing',function(){rc=0;stk=0;tp.style.display='none';rep('playing');});
    m.addEventListener('pause',function(){rep('paused');shHud();});
    m.addEventListener('timeupdate',function(){if(m.currentTime>0)lgt=m.currentTime;});
    m.addEventListener('error',function(){retry();});
    m.addEventListener('ended',function(){rep('ended');shHud();});
    m.addEventListener('click',shHud);
  }
  bind(vid);bind(aud);
  function runCmd(c,a){
    var m=cm(),n=parseFloat(a);
    if(c==='play'){tPlay(m);msg('Playing');}
    else if(c==='pause'){try{m.pause();}catch(e){}msg('Paused');}
    else if(c==='toggle'){if(m.paused)tPlay(m);else try{m.pause();}catch(e){}}
    else if(c==='rewind'){try{m.currentTime=0;lgt=0;tPlay(m);}catch(e){}msg('00:00');}
    else if(c==='seek'&&!isNaN(n)){try{m.currentTime=Math.max(0,n);lgt=m.currentTime;}catch(e){}}
    else if(c==='seekRel'&&!isNaN(n)){try{m.currentTime=Math.max(0,(m.currentTime||0)+n);lgt=m.currentTime;}catch(e){}msg((n>0?'+':'')+Math.round(n)+'s');}
    else if(c==='vol'&&!isNaN(n)){try{m.volume=Math.max(0,Math.min(1,n/100));m.muted=(n<=0);}catch(e){}msg('Vol '+Math.round(n)+'%');}
    else if(c==='mute'){try{m.muted=!m.muted;}catch(e){}}
    else if(c==='stop'){exPl();return;}
    rep(pl.classList.contains('open')?(m.paused?'paused':'playing'):'idle');
  }
  function rep(st){
    var m=cm(),p=ak==='image'?0:(m.currentTime||0),d=(ak==='image'||isNaN(m.duration))?0:(m.duration||0);
    var v=Math.round((typeof m.volume==='number'?m.volume:1)*100),mu=m.muted?1:0,pa=(m.paused||ak==='image')?1:0;
    var x=new XMLHttpRequest();x.open('GET','/api/report?p='+p.toFixed(1)+'&d='+d.toFixed(1)+'&paused='+pa+'&v='+v+'&m='+mu+'&s='+encodeURIComponent(st),true);x.send();
  }
  function poll(){
    var x=new XMLHttpRequest();x.open('GET','/api/status?tv=1&_t='+(new Date().getTime()),true);x.timeout=4000;
    x.onreadystatechange=function(){if(x.readyState===4&&x.status===200){try{
      var d=JSON.parse(x.responseText);g('cc1').innerText=d.code||'---';g('cc2').innerText=d.code||'';g('chost').innerText=d.host||location.host;
      if(d.paired||d.has){g('rad').classList.add('ok');g('tdot').classList.remove('wait');}
      if(d.has){g('st').innerText=d.t||'Connected';g('ss').innerText='Streaming from My Cloud File.';g('pnow').style.display='inline-block';}
      else if(d.paired){g('st').innerText='Phone Connected!';g('ss').innerText='Pick a video on phone.';}
      if(d.has&&d.v!==lv){lv=d.v;rc=0;lgt=0;goMed(d.u,d.k,d.t,d.v,0);}
      else if(d.cs!==undefined&&lcs!==-1&&d.cs!==lcs){lcs=d.cs;runCmd(d.cmd,d.ca);}
      if(lcs===-1&&d.cs!==undefined)lcs=d.cs;
      if(pl.classList.contains('open')&&ak!=='image'){
        var m=cm();if(!m.paused&&!m.ended&&m.readyState<3){if(Math.abs((m.currentTime||0)-lpt)<.05)stk++;else stk=0;lpt=m.currentTime||0;if(stk>=10){stk=0;retry();}}else stk=0;
        rep(m.paused?'paused':'playing');
      }
    }catch(e){}}};x.send();
  }
  document.addEventListener('keydown',function(e){
    var k=e.keyCode||e.which;
    if(g('pm').classList.contains('open')){if(k>=48&&k<=57)ad(String(k-48));else if(k===8)dd();else if(k===27||k===10009)clPair();return;}
    if(pl.classList.contains('open')){shHud();if(k===13||k===32)runCmd('toggle','');else if(k===37)runCmd('seekRel','-10');else if(k===39)runCmd('seekRel','10');else if(k===27||k===10009)exPl();}
  });
  poll();setInterval(poll,1000);
})();
</script></body></html>"""
    }
}
