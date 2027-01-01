package com.arjun.mytvcast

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

    fun getTvUrl(): String = "http://${getLanIp()}:$port/stream.mp4"

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
    }

    private fun buildConnection(url: String, method: String, range: String?): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 30000
            requestMethod = method
            setRequestProperty("User-Agent", targetUserAgent)
            setRequestProperty("Accept-Encoding", "identity")
            if (!targetCookie.isNullOrBlank()) setRequestProperty("Cookie", targetCookie)
            if (!range.isNullOrBlank()) setRequestProperty("Range", range)
        }
    }

    private fun openWithRedirects(startUrl: String, method: String, range: String?): HttpURLConnection {
        var current = startUrl
        repeat(10) {
            val conn = buildConnection(current, method, range)
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                if (loc.isNullOrBlank()) return conn
                conn.disconnect()
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        return buildConnection(current, method, range)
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
                sb.append("Content-Range: bytes $start-$end/$totalLen\r\n")
                sb.append("Content-Length: ${end - start + 1}\r\n")
                sb.append("Connection: close\r\n\r\n")
            } else {
                sb.append("HTTP/1.1 200 OK\r\n")
                sb.append("Content-Type: $mime\r\n")
                sb.append("Accept-Ranges: bytes\r\n")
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
                var line: String?
                while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                    if (line!!.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line!!.substringAfter(":").trim()
                    }
                }
                val isHead = reqLine.startsWith("HEAD", ignoreCase = true)

                val lUri = localUri
                val lRes = contentResolver
                if (lUri != null && lRes != null) {
                    headersSent = true
                    handleLocalFile(lUri, lRes, out, isHead, rangeHeader)
                    return
                }

                val remote = targetUrl ?: run {
                    headersSent = true
                    out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                val activeConn = openWithRedirects(remote, if (isHead) "HEAD" else "GET", rangeHeader)
                conn = activeConn

                val code = activeConn.responseCode
                val reason = reasonPhrase(code, activeConn.responseMessage)
                val rawType = activeConn.contentType?.trim()
                val cType = when {
                    rawType.isNullOrBlank() -> "video/mp4"
                    rawType.startsWith("application/octet-stream", ignoreCase = true) -> "video/mp4"
                    else -> rawType
                }
                val cLen = activeConn.getHeaderField("Content-Length")
                val cRange = activeConn.getHeaderField("Content-Range")
                val sb = StringBuilder("HTTP/1.1 $code $reason\r\n")
                sb.append("Content-Type: $cType\r\n")
                sb.append("Accept-Ranges: bytes\r\n")
                if (!cLen.isNullOrBlank()) sb.append("Content-Length: $cLen\r\n")
                if (!cRange.isNullOrBlank()) sb.append("Content-Range: $cRange\r\n")
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray())
                out.flush()
                headersSent = true

                if (!isHead) {
                    val stream = if (code in 200..299) activeConn.inputStream else activeConn.errorStream
                    stream?.use { input ->
                        val buf = ByteArray(64 * 1024)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                        }
                        out.flush()
                    }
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

    private fun getLanIp(): String {
        var fallback = "127.0.0.1"
        try {
            val nifs = NetworkInterface.getNetworkInterfaces()
            while (nifs.hasMoreElements()) {
                val nif = nifs.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: continue
                        if (ip.startsWith("192.168.")) return ip
                        fallback = ip
                    }
                }
            }
        } catch (_: Exception) {}
        return fallback
    }
}
