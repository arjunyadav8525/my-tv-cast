package com.arjun.mytvcast

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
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

    fun start(): String {
        if (!running) {
            running = true
            serverSocket = ServerSocket(port)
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

    private fun openWithRedirects(startUrl: String, method: String, range: String?): HttpURLConnection {
        var current = startUrl
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false; connectTimeout = 15000; readTimeout = 30000
                requestMethod = method
                setRequestProperty("User-Agent", targetUserAgent)
                if (!targetCookie.isNullOrBlank()) setRequestProperty("Cookie", targetCookie)
                if (!range.isNullOrBlank()) setRequestProperty("Range", range)
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                if (loc.isNullOrBlank()) return conn
                conn.disconnect()
                current = URL(URL(current), loc).toString()
            } else return conn
        }
        return URL(current).openConnection() as HttpURLConnection
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val out: OutputStream = s.getOutputStream()
            val reqLine = reader.readLine() ?: return
            var rangeHeader: String? = null
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                if (line!!.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line!!.substringAfter(":").trim()
                }
            }
            val remote = targetUrl ?: run {
                out.write("HTTP/1.1 404 Not Found\r\n\r\n".toByteArray()); return
            }
            val isHead = reqLine.startsWith("HEAD")
            val conn = openWithRedirects(remote, if (isHead) "HEAD" else "GET", rangeHeader)
            try {
                val code = conn.responseCode
                val cType = conn.contentType ?: "video/mp4"
                val cLen = conn.getHeaderField("Content-Length")
                val cRange = conn.getHeaderField("Content-Range")
                val sb = StringBuilder("HTTP/1.1 $code${conn.responseMessage ?: "OK"}\r\n")
                sb.append("Content-Type: $cType\r\nAccept-Ranges: bytes\r\n")
                if (!cLen.isNullOrBlank()) sb.append("Content-Length: $cLen\r\n")
                if (!cRange.isNullOrBlank()) sb.append("Content-Range: $cRange\r\n")
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray()); out.flush()
                if (!isHead) {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.use { input ->
                        val buf = ByteArray(64 * 1024); var n: Int
                        while (input.read(buf).also { n = it } != -1) out.write(buf, 0, n)
                        out.flush()
                    }
                }
            } catch (_: Exception) {
            } finally { conn.disconnect() }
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
