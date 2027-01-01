package com.arjun.mytvcast

import android.content.Context
import android.net.wifi.WifiManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

object DlnaCaster {

    data class TvDevice(val name: String, val controlUrl: String)

    fun discoverTvDevices(context: Context? = null): List<TvDevice> {
        val found = ConcurrentHashMap<String, TvDevice>()
        var lock: WifiManager.MulticastLock? = null
        try {
            val wm = context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            lock = wm?.createMulticastLock("mytvcast_ssdp")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        } catch (_: Exception) {}

        val targets = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "ssdp:all"
        )
        val ifaceAddrs = mutableListOf<Pair<NetworkInterface, Inet4Address>>()
        try {
            val nifs = NetworkInterface.getNetworkInterfaces()
            while (nifs.hasMoreElements()) {
                val nif = nifs.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val aEnum = nif.inetAddresses
                while (aEnum.hasMoreElements()) {
                    val a = aEnum.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) ifaceAddrs.add(nif to a)
                }
            }
        } catch (_: Exception) {}

        try {
            val threads = ifaceAddrs.map { (nif, localAddr) ->
                Thread {
                    var socket: MulticastSocket? = null
                    try {
                        socket = MulticastSocket(InetSocketAddress(localAddr, 0)).apply {
                            broadcast = true
                            soTimeout = 1500
                            try { timeToLive = 4; networkInterface = nif } catch (_: Exception) {}
                        }
                        val group = InetAddress.getByName("239.255.255.250")
                        for (st in targets) {
                            val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
                                "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n").toByteArray()
                            socket.send(DatagramPacket(msg, msg.size, group, 1900))
                        }
                        val buf = ByteArray(4096)
                        val end = System.currentTimeMillis() + 3200
                        while (System.currentTimeMillis() < end) {
                            try {
                                val p = DatagramPacket(buf, buf.size)
                                socket.receive(p)
                                val text = String(p.data, 0, p.length)
                                val m = Pattern.compile("LOCATION:\\s*(.+)", Pattern.CASE_INSENSITIVE).matcher(text)
                                if (m.find()) {
                                    val loc = m.group(1)?.trim() ?: continue
                                    if (!found.containsKey(loc)) parseDeviceXml(loc)?.let { found[loc] = it }
                                }
                            } catch (_: Exception) { break }
                        }
                    } catch (_: Exception) {
                    } finally { socket?.close() }
                }.apply { start() }
            }
            threads.forEach { try { it.join(3600) } catch (_: Exception) {} }
        } finally {
            try { if (lock?.isHeld == true) lock.release() } catch (_: Exception) {}
        }
        return found.values.toList()
    }

    private fun parseDeviceXml(location: String): TvDevice? {
        return try {
            val conn = (URL(location).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3000; readTimeout = 3000
            }
            val xml = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            conn.disconnect()
            val name = Pattern.compile("<friendlyName>(.*?)</friendlyName>").matcher(xml)
                .let { if (it.find()) it.group(1)?.trim() else "Smart TV" } ?: "Smart TV"
            val avBlock = xml.substringAfter("AVTransport:", "")
            if (avBlock.isEmpty()) return null
            val ctrl = Pattern.compile("<controlURL>(.*?)</controlURL>").matcher(avBlock)
                .let { if (it.find()) it.group(1)?.trim() else null } ?: return null
            TvDevice(name, URL(URL(location), ctrl).toString())
        } catch (_: Exception) { null }
    }

    fun castAndPlay(device: TvDevice, url: String, title: String, startSec: Long = 0, mediaKind: String = "video", mimeType: String = "video/mp4"): Boolean {
        val u = escapeXml(url); val t = escapeXml(title)
        val upnpCls = when (mediaKind) {
            "image" -> "object.item.imageItem.photo"
            "audio" -> "object.item.audioItem.musicTrack"
            else -> "object.item.videoItem"
        }
        val mime = mimeType.ifBlank { if (mediaKind == "image") "image/jpeg" else if (mediaKind == "audio") "audio/mpeg" else "video/mp4" }
        val flags = if (mediaKind == "image") "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000"
            else "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        val proto = "http-get:*:$mime:$flags"
        val setBody = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>
<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID>
<CurrentURI>$u</CurrentURI>
<CurrentURIMetaData>&lt;DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"&gt;&lt;item id="0" parentID="-1" restricted="1"&gt;&lt;dc:title&gt;$t&lt;/dc:title&gt;&lt;upnp:class&gt;$upnpCls&lt;/upnp:class&gt;&lt;res protocolInfo="$proto"&gt;$u&lt;/res&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</CurrentURIMetaData>
</u:SetAVTransportURI></s:Body></s:Envelope>"""
        val playBody = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>
<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>
</s:Body></s:Envelope>"""
        val svc = "urn:schemas-upnp-org:service:AVTransport:1"
        if (!sendSoap(device.controlUrl, "\"$svc#SetAVTransportURI\"", setBody)) return false
        if (mediaKind == "image") { sendSoap(device.controlUrl, "\"$svc#Play\"", playBody); return true }
        val ok = sendSoap(device.controlUrl, "\"$svc#Play\"", playBody)
        if (ok && startSec > 2) {
            val h = startSec / 3600; val m = (startSec % 3600) / 60; val s = startSec % 60
            val target = String.format("%02d:%02d:%02d", h, m, s)
            val seekBody = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>
<u:Seek xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$target</Target></u:Seek>
</s:Body></s:Envelope>"""
            sendSoap(device.controlUrl, "\"$svc#Seek\"", seekBody)
        }
        return ok
    }

    private fun sendSoap(url: String, action: String, body: String): Boolean {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 5000; readTimeout = 5000
                setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                setRequestProperty("SOAPACTION", action)
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode; conn.disconnect()
            code in 200..299
        } catch (_: Exception) { false }
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun soapEnv(svc: String, inner: String) = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>$inner</s:Body></s:Envelope>"""
    fun play(d: TvDevice) = sendSoap(d.controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", soapEnv("", "<u:Play xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>"))
    fun pause(device: TvDevice) = sendSoap(device.controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#Pause\"", soapEnv("", "<u:Pause xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:Pause>"))
    fun stop(d: TvDevice) = sendSoap(d.controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#Stop\"", soapEnv("", "<u:Stop xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:Stop>"))
    fun seek(d: TvDevice, sec: Long): Boolean {
        val s = sec.coerceAtLeast(0L); val t = String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        return sendSoap(d.controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#Seek\"", soapEnv("", "<u:Seek xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$t</Target></u:Seek>"))
    }
    fun getPositionInfo(d: TvDevice): Pair<Long, Long>? {
        val body = soapEnv("", "<u:GetPositionInfo xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:GetPositionInfo>")
        val xml = try {
            val c = (URL(d.controlUrl).openConnection() as HttpURLConnection).apply { requestMethod = "POST"; doOutput = true; connectTimeout = 4000; readTimeout = 4000; setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\""); setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#GetPositionInfo\"") }
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val r = if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else null; c.disconnect(); r
        } catch (_: Exception) { null } ?: return null
        fun hms(v: String): Long { val p = v.trim().split(":"); return if (p.size == 3) (p[0].toLongOrNull() ?: 0) * 3600 + (p[1].toLongOrNull() ?: 0) * 60 + (p[2].substringBefore(".").toLongOrNull() ?: 0) else 0L }
        val rel = Regex("<RelTime>([^<]+)</RelTime>").find(xml)?.groupValues?.get(1) ?: return null
        val dur = Regex("<TrackDuration>([^<]+)</TrackDuration>").find(xml)?.groupValues?.get(1) ?: "00:00:00"
        return hms(rel) to hms(dur)
    }

}
