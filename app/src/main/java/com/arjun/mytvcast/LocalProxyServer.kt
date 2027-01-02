package com.arjun.mytvcast
import java.net.URLEncoder
import java.net.URLDecoder

import android.content.ContentResolver
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors

class LocalProxyServer(private val port: Int = 8999) {

    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val mediaVersion = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile var currentTitle: String = "My TV Cast"
    @Volatile var currentMediaKind: String = "video"
    @Volatile var currentMimeType: String = "video/mp4"
    @Volatile var targetReferer: String? = null
    @Volatile var targetAuthHeader: String? = null
    fun markUpdated() { mediaVersion.incrementAndGet() }

    @Volatile var targetUrl: String? = null
    @Volatile var targetCookie: String? = null
    @Volatile var targetUserAgent: String = "Mozilla/5.0"
    @Volatile var localUri: Uri? = null
    @Volatile var contentResolver: ContentResolver? = null

    fun start(): String {
        if (!running) {
            running = true
            serverSocket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            pool.execute {
                while (running) {
                    try {
                        val c = serverSocket?.accept() ?: break
                        pool.execute { handleClient(c) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }
        }
        return "http://127.0.0.1:$port/stream.mp4"
    }

    private fun getMediaPath(): String {
        val v = mediaVersion.get()
        val u = targetUrl?.lowercase() ?: ""
        val m = currentMimeType.lowercase()
        return when {
            m.contains("mpegurl") || u.contains(".m3u8") || u.contains("/share/streaming") || u.contains("type=m3u8") -> "stream_$v.m3u8"
            currentMediaKind == "image" -> "img_$v.jpg"
            currentMediaKind == "audio" -> "aud_$v.mp3"
            else -> "vid_$v.mp4"
        }
    }
    fun getTvUrl(): String = "http://${getLanIp()}:$port/${getMediaPath()}"
    fun getBrowserUrl(): String = "http://${getLanIp()}:$port/tv"

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
    }

    private fun autoReferer(url: String): String? {
        if (!targetReferer.isNullOrBlank()) return targetReferer
        val u = url.lowercase()
        return if (u.contains("terabox") || u.contains("1024tera") || u.contains("freeterabox") || u.contains("nephobox") || u.contains("dubox")) "https://www.1024terabox.com/" else null
    }
    private fun buildConnection(url: String, method: String, range: String?, ckOverride: String? = null): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false; connectTimeout = 12000; readTimeout = 60000; requestMethod = method
            val ua = if (targetUserAgent.isNullOrBlank()) "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36" else targetUserAgent
            setRequestProperty("User-Agent", ua); setRequestProperty("Accept", "*/*"); setRequestProperty("Accept-Encoding", "identity"); setRequestProperty("Connection", "keep-alive")
            autoReferer(url)?.let { setRequestProperty("Referer", it) }
            targetAuthHeader?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Authorization", it) }
            val ck = if (!ckOverride.isNullOrBlank()) ckOverride else targetCookie
            if (!ck.isNullOrBlank()) setRequestProperty("Cookie", ck)
            if (!range.isNullOrBlank()) setRequestProperty("Range", range)
        }
    }
    private fun openOnce(startUrl: String, method: String, range: String?): HttpURLConnection {
        val jar = linkedMapOf<String, String>()
        targetCookie?.split(";")?.forEach { p -> val i = p.indexOf('='); if (i > 0) jar[p.substring(0, i).trim()] = p.substring(i + 1).trim() }
        var cur = startUrl; val stickyRef = autoReferer(startUrl)
        repeat(12) {
            val ck = if (jar.isEmpty()) null else jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
            val c = buildConnection(cur, method, range, ck).apply { if (!stickyRef.isNullOrBlank()) setRequestProperty("Referer", stickyRef) }; val code = c.responseCode
            c.headerFields["Set-Cookie"]?.forEach { h -> val kv = h.substringBefore(";").trim(); val i = kv.indexOf('='); if (i > 0) jar[kv.substring(0, i).trim()] = kv.substring(i + 1).trim() }
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location"); if (loc.isNullOrBlank()) return c
                c.disconnect(); cur = URL(URL(cur), loc).toString()
            } else return c
        }
        val ck = if (jar.isEmpty()) null else jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return buildConnection(cur, method, range, ck)
    }
    private fun openWithRedirects(startUrl: String, method: String, range: String?): HttpURLConnection {
        var err: Exception? = null
        repeat(2) { a ->
            try {
                val c = openOnce(startUrl, method, range)
                if (method == "HEAD" && c.responseCode >= 400) { c.disconnect(); return openOnce(startUrl, "GET", "bytes=0-0") }
                return c
            } catch (e: Exception) {
                err = e
                if (method == "HEAD") try { return openOnce(startUrl, "GET", "bytes=0-0") } catch (_: Exception) {}
                if (a == 0) try { Thread.sleep(400) } catch (_: Exception) {}
            }
        }
        throw err ?: java.io.IOException("Upstream failed")
    }
    private fun reasonPhrase(code: Int, raw: String?): String {
        val clean = raw?.replace("\r", "")?.replace("\n", "")?.trim()
        if (!clean.isNullOrBlank()) return clean
        return when (code) {
            200 -> "OK"
            206 -> "Partial Content"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            416 -> "Range Not Satisfiable"
            502 -> "Bad Gateway"
            else -> "Status"
        }
    }

    private fun handleLocalFile(uri: Uri, resolver: ContentResolver, out: OutputStream, isHead: Boolean, rangeHeader: String?) {
        val afd = resolver.openAssetFileDescriptor(uri, "r") ?: run {
            out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return
        }
        afd.use { desc ->
            val totalLen = desc.length
            val mime = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "video/mp4"
            var start = 0L
            var end = if (totalLen > 0) totalLen - 1 else -1L
            var isPartial = false

            if (!rangeHeader.isNullOrBlank() && totalLen > 0) {
                val m = Regex("bytes=(\\d*)-(\\d*)").find(rangeHeader)
                if (m != null) {
                    val sStr = m.groupValues[1]
                    val eStr = m.groupValues[2]
                    if (sStr.isNotEmpty()) {
                        start = sStr.toLongOrNull() ?: 0L
                        end = eStr.toLongOrNull()?.coerceAtMost(totalLen - 1) ?: (totalLen - 1)
                    } else if (eStr.isNotEmpty()) {
                        val suffix = eStr.toLongOrNull() ?: 0L
                        start = (totalLen - suffix).coerceAtLeast(0L)
                        end = totalLen - 1
                    }
                    if (start <= end && start < totalLen) isPartial = true
                }
            }

            val sb = StringBuilder()
            if (isPartial) {
                sb.append("HTTP/1.1 206 Partial Content\r\n")
                sb.append("Content-Type: $mime\r\n")
                sb.append("Accept-Ranges: bytes\r\n")
                sb.append("Access-Control-Allow-Origin: *\r\n")
                sb.append("Content-Range: bytes $start-$end/$totalLen\r\n")
                sb.append("Content-Length: ${end - start + 1}\r\n")
                sb.append("Connection: close\r\n\r\n")
            } else {
                sb.append("HTTP/1.1 200 OK\r\n")
                sb.append("Content-Type: $mime\r\n")
                sb.append("Accept-Ranges: bytes\r\n")
                sb.append("Access-Control-Allow-Origin: *\r\n")
                if (totalLen > 0) sb.append("Content-Length: $totalLen\r\n")
                sb.append("Connection: close\r\n\r\n")
            }
            out.write(sb.toString().toByteArray())
            out.flush()

            if (!isHead) {
                desc.createInputStream().use { input ->
                    var toSkip = start
                    while (toSkip > 0) {
                        val s = input.skip(toSkip)
                        if (s <= 0) break
                        toSkip -= s
                    }
                    val buf = ByteArray(64 * 1024)
                    var remaining = if (isPartial) (end - start + 1) else Long.MAX_VALUE
                    while (remaining > 0) {
                        val want = minOf(buf.size.toLong(), remaining).toInt()
                        val n = input.read(buf, 0, want)
                        if (n == -1) break
                        out.write(buf, 0, n)
                        if (isPartial) remaining -= n
                    }
                    out.flush()
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            val out: OutputStream = s.getOutputStream()
            var conn: HttpURLConnection? = null
            var headersSent = false
            try {
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val reqLine = reader.readLine() ?: return
                var rangeHeader: String? = null
            var hostHeader: String? = null
                var line: String?
                while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                    if (line!!.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line!!.substringAfter(":").trim()
                } else if (line!!.startsWith("Host:", ignoreCase = true)) {
                    hostHeader = line!!.substringAfter(":").trim()
                    }
                }
                val isHead = reqLine.startsWith("HEAD", ignoreCase = true)
                val path = reqLine.split(" ").getOrNull(1)?.substringBefore("?") ?: "/"
                if (path == "/" || path == "/tv") {
                    headersSent = true; sendText(out, "text/html; charset=utf-8", TV_HTML); return
                }
                if (path == "/api/status") {
                    headersSent = true
                    val has = (localUri != null && contentResolver != null) || !targetUrl.isNullOrBlank()
                    val st = currentTitle.replace("\\", "\\\\").replace("\"", "\\\"")
                    val u = "/" + getMediaPath()
                    sendText(out, "application/json; charset=utf-8", "{\"has\":$has,\"v\":${mediaVersion.get()},\"t\":\"$st\",\"k\":\"$currentMediaKind\",\"u\":\"$u\"}")
                    return
                }

                val lUri = localUri
                val lRes = contentResolver
                if (lUri != null && lRes != null) {
                    headersSent = true
                    handleLocalFile(lUri, lRes, out, isHead, rangeHeader)
                    return
                }

                val reqTarget = reqLine.split(" ").getOrNull(1) ?: "/"
            val remote = if (path == "/p" && reqTarget.contains("u=")) URLDecoder.decode(reqTarget.substringAfter("u=").substringBefore("&"), "UTF-8")
            else targetUrl ?: run { headersSent = true; out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
            val activeConn = openWithRedirects(remote, if (isHead) "HEAD" else "GET", rangeHeader)
            conn = activeConn; val code = activeConn.responseCode; val reason = reasonPhrase(code, activeConn.responseMessage)
            val rawType = activeConn.contentType?.trim()
            val cType = when { rawType.isNullOrBlank() -> currentMimeType.ifBlank { "video/mp4" }; rawType.startsWith("application/octet-stream", true) -> currentMimeType.ifBlank { "video/mp4" }; else -> rawType }
            val isM3u8 = !isHead && code in 200..299 && (cType.contains("mpegurl", true) || (remote.substringBefore("?").endsWith(".m3u8", true) || remote.contains("/share/streaming", true) || remote.contains("type=m3u8", true)))
            if (isM3u8) {
                val base = activeConn.url.toString(); val txt = activeConn.inputStream.bufferedReader().use { it.readText() }
                val baseProxy = "http://${hostHeader ?: "${getLanIp()}:$port"}"
                val rw = txt.lines().joinToString("\n") { ln -> val t = ln.trim(); when {
                    t.isEmpty() -> ln
                    t.startsWith("#") -> Regex("URI=\"([^\"]+)\"").replace(ln) { m -> "URI=\"$baseProxy/p?u=${URLEncoder.encode(URL(URL(base), m.groupValues[1]).toString(), "UTF-8")}\"" }
                    else -> "$baseProxy/p?u=${URLEncoder.encode(URL(URL(base), t).toString(), "UTF-8")}"
                } }.toByteArray(Charsets.UTF_8)
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: ${rw.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(rw); out.flush(); headersSent = true; return
            }
            var cLen = activeConn.getHeaderField("Content-Length"); val cRange = activeConn.getHeaderField("Content-Range"); if (isHead && !cRange.isNullOrBlank() && cRange.contains("/")) { cLen = cRange.substringAfter("/").trim() }
            val sb = StringBuilder("HTTP/1.1 $code $reason\r\nContent-Type: $cType\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n")
            if (!cLen.isNullOrBlank()) sb.append("Content-Length: $cLen\r\n")
            if (!cRange.isNullOrBlank()) sb.append("Content-Range: $cRange\r\n")
            sb.append("Connection: close\r\n\r\n"); out.write(sb.toString().toByteArray()); out.flush(); headersSent = true
            if (!isHead) {
                val st = if (code in 200..299) activeConn.inputStream else activeConn.errorStream
                st?.use { inp -> val buf = ByteArray(65536); var n: Int; while (inp.read(buf).also { n = it } != -1) out.write(buf, 0, n); out.flush() }
            }
        } catch (e: Exception) {
                if (!headersSent) {
                    try {
                        val msg = (e.message ?: "Proxy error").toByteArray()
                        val err = "HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n"
                        out.write(err.toByteArray())
                        out.write(msg)
                        out.flush()
                    } catch (_: Exception) {}
                }
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
    }

    private fun sendText(out: OutputStream, ct: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 200 OK\r\nContent-Type: $ct\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(b); out.flush()
    }

    private fun getLanIp(): String {
        var best: String? = null; var fallback = "127.0.0.1"
        try {
            val nifs = NetworkInterface.getNetworkInterfaces()
            while (nifs.hasMoreElements()) {
                val nif = nifs.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val n = nif.name.lowercase()
                val lan = n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") || n.startsWith("eth")
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: continue
                        if (lan && ip.startsWith("192.168.")) return ip
                        if (lan && best == null) best = ip
                        if (ip.startsWith("192.168.") && best == null) best = ip
                        fallback = ip
                    }
                }
            }
        } catch (_: Exception) {}
        return best ?: fallback
    }

    companion object {
        private val TV_HTML = """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>My TV Cast</title><style>
*{box-sizing:border-box;margin:0;padding:0}body{background:#050810;color:#fff;font-family:sans-serif;height:100vh;width:100vw;overflow:hidden}
#v,#im{width:100vw;height:100vh;background:#000;object-fit:contain;display:none}
#auBox{display:none;height:100vh;flex-direction:column;align-items:center;justify-content:center;gap:20px;padding:24px;text-align:center}
#auBox h2{color:#22D3EE;font-size:28px}#au{width:80%;max-width:540px}
#gate{position:fixed;inset:0;background:#050810;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:16px;z-index:20;text-align:center;padding:20px}
#gate h1{color:#22D3EE;font-size:30px}#gate p{color:#CBD5E1;font-size:17px;max-width:520px}
#go{background:#0891B2;color:#fff;border:3px solid #22D3EE;border-radius:12px;padding:16px 32px;font-size:20px;font-weight:bold;cursor:pointer}
#bar{position:fixed;top:12px;left:12px;right:12px;display:none;justify-content:space-between;align-items:center;background:rgba(15,23,42,.82);padding:10px 16px;border-radius:10px;z-index:10}
#st{color:#22D3EE;font-size:15px;font-weight:bold}.bs button{background:#1E293B;color:#fff;border:1px solid #334155;border-radius:6px;padding:7px 12px;margin-left:6px;cursor:pointer}
</style></head><body>
<div id="gate"><h1>My TV Cast Receiver</h1><p>Offline TV Browser Mode ready hai. Remote se button dabayein, phir phone se Video, Photo ya Music play karein.</p><button id="go" autofocus onclick="start()">Connect &amp; Start</button></div>
<div id="bar"><div id="st">Connected - Phone se media play karein...</div><div class="bs"><button onclick="sk(-10)">-10s</button><button onclick="pp()">Play/Pause</button><button onclick="sk(10)">+10s</button></div></div>
<video id="v" controls playsinline></video><img id="im"><div id="auBox"><h2 id="auT">Music</h2><audio id="au" controls></audio></div>
<script>
var v=document.getElementById('v'),im=document.getElementById('im'),au=document.getElementById('au'),auBox=document.getElementById('auBox'),st=document.getElementById('st'),ok=false,lv=-1,cur='video';
function start(){ok=true;document.getElementById('gate').style.display='none';document.getElementById('bar').style.display='flex';poll();setInterval(poll,1500);}
function poll(){if(!ok)return;fetch('/api/status?t='+Date.now()).then(function(r){return r.json();}).then(function(d){
if(!d.has||d.v===lv)return;lv=d.v;cur=d.k||'video';st.textContent=d.t||'Playing';
v.pause();au.pause();v.style.display='none';im.style.display='none';auBox.style.display='none';
if(cur==='image'){im.src=d.u;im.style.display='block';}
else if(cur==='audio'){document.getElementById('auT').textContent=d.t||'Music';auBox.style.display='flex';au.src=d.u;au.load();au.play().catch(function(){});}
else{v.style.display='block';v.src=d.u;v.load();v.play().catch(function(){st.textContent='Loaded - Remote se Play dabayein';});}
}).catch(function(){});}
function pp(){var m=cur==='audio'?au:v;if(m.paused)m.play();else m.pause();}
function sk(s){var m=cur==='audio'?au:v;try{m.currentTime=Math.max(0,m.currentTime+s);}catch(e){}}
document.addEventListener('keydown',function(e){if(!ok){if(e.key==='Enter')start();return;}if(e.key==='ArrowRight')sk(10);else if(e.key==='ArrowLeft')sk(-10);else if(e.key===' ')pp();});
</script></body></html>"""
    }
}
