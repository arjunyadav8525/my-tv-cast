package com.arjun.mytvcast

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.regex.Pattern

object DlnaCaster {

    data class TvDevice(val name: String, val controlUrl: String)

    fun discoverTvDevices(): List<TvDevice> {
        val found = mutableMapOf<String, TvDevice>()
        val msg = "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
            "ST: urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n"
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply { soTimeout = 2500 }
            val data = msg.toByteArray()
            socket.send(DatagramPacket(data, data.size, InetAddress.getByName("239.255.255.250"), 1900))
            val buf = ByteArray(4096); val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                try {
                    val p = DatagramPacket(buf, buf.size); socket.receive(p)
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
                .let { if (it.find()) it.group(1) else "Smart TV" } ?: "Smart TV"
            val avBlock = xml.substringAfter("AVTransport:1", "")
            val ctrl = Pattern.compile("<controlURL>(.*?)</controlURL>").matcher(avBlock)
                .let { if (it.find()) it.group(1) else null } ?: return null
            TvDevice(name, URL(URL(location), ctrl).toString())
        } catch (_: Exception) { null }
    }

    fun castAndPlay(device: TvDevice, url: String, title: String, startSec: Long = 0): Boolean {
        val u = escapeXml(url); val t = escapeXml(title)
        val setBody = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>
<u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID>
<CurrentURI>$u</CurrentURI>
<CurrentURIMetaData>&lt;DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"&gt;&lt;item id="0" parentID="-1" restricted="1"&gt;&lt;dc:title&gt;$t&lt;/dc:title&gt;&lt;upnp:class&gt;object.item.videoItem&lt;/upnp:class&gt;&lt;res protocolInfo="http-get:*:video/mp4:*"&gt;$u&lt;/res&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</CurrentURIMetaData>
</u:SetAVTransportURI></s:Body></s:Envelope>"""
        val playBody = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>
<u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>
</s:Body></s:Envelope>"""
        val svc = "urn:schemas-upnp-org:service:AVTransport:1"
        if (!sendSoap(device.controlUrl, "\"$svc#SetAVTransportURI\"", setBody)) return false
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
}
