package com.arjun.mytvcast

import android.content.Context
import android.net.wifi.WifiManager
import java.net.*
import java.util.LinkedHashSet
import java.util.Locale

object DlnaCaster {

    data class TvDevice(
        val name: String,
        val controlUrl: String,
        val renderingUrl: String = "",
        val hostIp: String = ""
    )

    private const val PREFS = "mytvcast_tv_prefs"
    private const val AVT_NS = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RC_NS = "urn:schemas-upnp-org:service:RenderingControl:1"

    fun saveLastDevice(context: Context, dev: TvDevice) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("name", dev.name)
                .putString("ctrl", dev.controlUrl)
                .putString("rc", dev.renderingUrl)
                .putString("ip", dev.hostIp)
                .apply()
        } catch (_: Exception) {}
    }

    fun loadLastDevice(context: Context): TvDevice? {
        return try {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val name = sp.getString("name", null) ?: return null
            val ctrl = sp.getString("ctrl", null) ?: return null
            val rc = sp.getString("rc", "") ?: ""
            val ip = sp.getString("ip", "") ?: ""
            TvDevice(name, ctrl, rc, ip)
        } catch (_: Exception) { null }
    }

    fun isReachable(dev: TvDevice, timeoutMs: Int = 900): Boolean {
        return try {
            val u = URL(dev.controlUrl)
            val port = if (u.port > 0) u.port else 80
            Socket().use { s ->
                s.connect(InetSocketAddress(u.host, port), timeoutMs)
                true
            }
        } catch (_: Exception) { false }
    }

    fun autoDiscoverFirst(context: Context): TvDevice? {
        val last = loadLastDevice(context)
        if (last != null && isReachable(last, 800)) return last
        val found = discoverTvDevices(context)
        val pick = found.firstOrNull()
        if (pick != null) saveLastDevice(context, pick)
        return pick
    }

    fun discoverTvDevices(context: Context? = null): List<TvDevice> {
        var lock: WifiManager.MulticastLock? = null
        try {
            val wm = context?.applicationContext
                ?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            lock = wm?.createMulticastLock("mytvcast_ssdp")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {}

        val locations = LinkedHashSet<String>()
        val targets = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            AVT_NS,
            "upnp:rootdevice"
        )
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
                soTimeout = 700
            }
            val group = InetAddress.getByName("239.255.255.250")
            for (pass in 1..2) {
                for (st in targets) {
                    val req = "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\n" +
                        "ST: $st\r\n\r\n"
                    val data = req.toByteArray(Charsets.UTF_8)
                    try {
                        sock.send(DatagramPacket(data, data.size, group, 1900))
                    } catch (_: Exception) {}
                }
                val endMs = System.currentTimeMillis() + if (pass == 1) 1400L else 1100L
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < endMs) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val txt = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val m = Regex("(?im)^LOCATION:\\s*(\\S+)").find(txt)
                        if (m != null) locations.add(m.groupValues[1].trim())
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
        } finally {
            try { sock?.close() } catch (_: Exception) {}
            try { if (lock?.isHeld == true) lock.release() } catch (_: Throwable) {}
        }

        val devices = ArrayList<TvDevice>()
        val seenCtrl = HashSet<String>()
        for (loc in locations) {
            val dev = parseDeviceXml(loc) ?: continue
            if (seenCtrl.add(dev.controlUrl)) devices.add(dev)
        }
        if (context != null) {
            val last = loadLastDevice(context)
            if (last != null && seenCtrl.add(last.controlUrl) && isReachable(last, 700)) {
                devices.add(0, last)
            }
        }
        return devices.sortedByDescending {
            val n = it.name.lowercase()
            when {
                n.contains("samsung") -> 3
                n.contains("tv") -> 2
                else -> 1
            }
        }
    }

    private fun parseDeviceXml(locationUrl: String): TvDevice? {
        return try {
            val conn = (URL(locationUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                requestMethod = "GET"
            }
            val xml = try {
                if (conn.responseCode !in 200..299) return null
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally { conn.disconnect() }

            val base = URL(locationUrl)
            val name = Regex("<friendlyName>(.*?)</friendlyName>", RegexOption.DOT_MATCHES_ALL)
                .find(xml)?.groupValues?.get(1)?.trim()?.ifBlank { "Smart TV" } ?: "Smart TV"

            var avtCtrl = ""
            var rcCtrl = ""
            val svcRx = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL)
            for (m in svcRx.findAll(xml)) {
                val block = m.groupValues[1]
                val st = Regex("<serviceType>(.*?)</serviceType>", RegexOption.DOT_MATCHES_ALL)
                    .find(block)?.groupValues?.get(1)?.trim() ?: ""
                val cu = Regex("<controlURL>(.*?)</controlURL>", RegexOption.DOT_MATCHES_ALL)
                    .find(block)?.groupValues?.get(1)?.trim() ?: ""
                if (cu.isEmpty()) continue
                val abs = try { URL(base, cu).toString() } catch (_: Exception) { cu }
                if (st.contains("AVTransport", ignoreCase = true) && avtCtrl.isEmpty()) {
                    avtCtrl = abs
                } else if (st.contains("RenderingControl", ignoreCase = true) && rcCtrl.isEmpty()) {
                    rcCtrl = abs
                }
            }
            if (avtCtrl.isEmpty()) return null
            if (rcCtrl.isEmpty() && avtCtrl.contains("AVTransport")) {
                rcCtrl = avtCtrl.replace("AVTransport", "RenderingControl")
            }
            TvDevice(name, avtCtrl, rcCtrl, base.host ?: "")
        } catch (_: Exception) { null }
    }

    fun castAndPlay(
        device: TvDevice,
        url: String,
        title: String,
        startSec: Long = 0,
        mediaKind: String = "video",
        mimeType: String = "video/mp4"
    ): Boolean {
        try { stop(device) } catch (_: Exception) {}
        try { Thread.sleep(150) } catch (_: Exception) {}

        val meta = buildDidl(url, title, mediaKind, mimeType)
        val setBody = "<u:SetAVTransportURI xmlns:u=\"$AVT_NS\">" +
            "<InstanceID>0</InstanceID>" +
            "<CurrentURI>${escapeXml(url)}</CurrentURI>" +
            "<CurrentURIMetaData>${escapeXml(meta)}</CurrentURIMetaData>" +
            "</u:SetAVTransportURI>"

        var ok = sendSoap(device.controlUrl, "\"$AVT_NS#SetAVTransportURI\"", setBody)
        if (!ok) {
            val simpleBody = "<u:SetAVTransportURI xmlns:u=\"$AVT_NS\">" +
                "<InstanceID>0</InstanceID>" +
                "<CurrentURI>${escapeXml(url)}</CurrentURI>" +
                "<CurrentURIMetaData></CurrentURIMetaData>" +
                "</u:SetAVTransportURI>"
            ok = sendSoap(device.controlUrl, "\"$AVT_NS#SetAVTransportURI\"", simpleBody)
        }
        if (!ok) return false

        try { Thread.sleep(180) } catch (_: Exception) {}
        val played = play(device)
        if (played && startSec > 2L) {
            try { Thread.sleep(500) } catch (_: Exception) {}
            seek(device, startSec)
        }
        return played
    }

    private fun buildDidl(url: String, title: String, kind: String, mime: String): String {
        val cleanMime = mime.substringBefore(";").trim().ifBlank { "video/mp4" }
        val upnpClass = when (kind.lowercase()) {
            "audio" -> "object.item.audioItem.musicTrack"
            "image" -> "object.item.imageItem.photo"
            else -> "object.item.videoItem.movie"
        }
        val flags = if (kind.lowercase() == "image") {
            "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00D00000000000000000000000000000"
        } else {
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        }
        val safeTitle = escapeXml(title.ifBlank { "My Cloud File" })
        val safeUrl = escapeXml(url)
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>$safeTitle</dc:title>" +
            "<upnp:class>$upnpClass</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$cleanMime:$flags\">$safeUrl</res>" +
            "</item></DIDL-Lite>"
    }

    fun play(d: TvDevice): Boolean = sendSoap(
        d.controlUrl, "\"$AVT_NS#Play\"",
        "<u:Play xmlns:u=\"$AVT_NS\"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>"
    )

    fun pause(device: TvDevice): Boolean = sendSoap(
        device.controlUrl, "\"$AVT_NS#Pause\"",
        "<u:Pause xmlns:u=\"$AVT_NS\"><InstanceID>0</InstanceID></u:Pause>"
    )

    fun stop(d: TvDevice): Boolean = sendSoap(
        d.controlUrl, "\"$AVT_NS#Stop\"",
        "<u:Stop xmlns:u=\"$AVT_NS\"><InstanceID>0</InstanceID></u:Stop>"
    )

    fun seek(d: TvDevice, sec: Long): Boolean {
        val s = Math.max(0L, sec)
        val hh = s / 3600L; val mm = (s % 3600L) / 60L; val ss = s % 60L
        val target = String.format(Locale.US, "%02d:%02d:%02d", hh, mm, ss)
        return sendSoap(
            d.controlUrl, "\"$AVT_NS#Seek\"",
            "<u:Seek xmlns:u=\"$AVT_NS\"><InstanceID>0</InstanceID>" +
                "<Unit>REL_TIME</Unit><Target>$target</Target></u:Seek>"
        )
    }

    fun getPositionInfo(d: TvDevice): Pair<Long, Long>? {
        val (code, resp) = sendSoapResp(
            d.controlUrl, "\"$AVT_NS#GetPositionInfo\"",
            "<u:GetPositionInfo xmlns:u=\"$AVT_NS\"><InstanceID>0</InstanceID></u:GetPositionInfo>"
        )
        if (code !in 200..299 || resp.isEmpty()) return null
        val rel = Regex("<RelTime>(.*?)</RelTime>").find(resp)?.groupValues?.get(1) ?: "00:00:00"
        val dur = Regex("<TrackDuration>(.*?)</TrackDuration>").find(resp)?.groupValues?.get(1) ?: "00:00:00"
        return Pair(hms(rel), hms(dur))
    }

    private fun rcUrl(d: TvDevice): String {
        if (d.renderingUrl.isNotBlank()) return d.renderingUrl
        if (d.controlUrl.contains("AVTransport")) {
            return d.controlUrl.replace("AVTransport", "RenderingControl")
        }
        return ""
    }

    fun getVolume(d: TvDevice): Int? {
        val u = rcUrl(d); if (u.isEmpty()) return null
        val (code, resp) = sendSoapResp(
            u, "\"$RC_NS#GetVolume\"",
            "<u:GetVolume xmlns:u=\"$RC_NS\"><InstanceID>0</InstanceID>" +
                "<Channel>Master</Channel></u:GetVolume>"
        )
        if (code !in 200..299) return null
        return Regex("<CurrentVolume>(\\d+)</CurrentVolume>")
            .find(resp)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
    }

    fun setVolume(d: TvDevice, vol: Int): Boolean {
        val u = rcUrl(d); if (u.isEmpty()) return false
        val v = vol.coerceIn(0, 100)
        return sendSoap(
            u, "\"$RC_NS#SetVolume\"",
            "<u:SetVolume xmlns:u=\"$RC_NS\"><InstanceID>0</InstanceID>" +
                "<Channel>Master</Channel><DesiredVolume>$v</DesiredVolume></u:SetVolume>"
        )
    }

    fun setMute(d: TvDevice, mute: Boolean): Boolean {
        val u = rcUrl(d); if (u.isEmpty()) return false
        val mv = if (mute) "1" else "0"
        return sendSoap(
            u, "\"$RC_NS#SetMute\"",
            "<u:SetMute xmlns:u=\"$RC_NS\"><InstanceID>0</InstanceID>" +
                "<Channel>Master</Channel><DesiredMute>$mv</DesiredMute></u:SetMute>"
        )
    }

    fun hms(v: String): Long {
        val clean = v.trim().substringBefore('.')
        val parts = clean.split(":")
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val s = parts[2].toLongOrNull() ?: return 0L
        return Math.max(0L, h * 3600L + m * 60L + s)
    }

    private fun sendSoap(url: String, action: String, body: String): Boolean =
        sendSoapResp(url, action, body).first in 200..299

    private fun sendSoapResp(url: String, action: String, body: String): Pair<Int, String> {
        return try {
            val env = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                "<s:Body>$body</s:Body></s:Envelope>"
            val bytes = env.toByteArray(Charsets.UTF_8)
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 5000
                doOutput = true
                setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                setRequestProperty("SOAPACTION", action)
                setRequestProperty("Connection", "close")
                setFixedLengthStreamingMode(bytes.size)
            }
            try {
                c.outputStream.use { it.write(bytes) }
                val code = c.responseCode
                val ins = if (code in 200..299) c.inputStream else c.errorStream
                val resp = ins?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                Pair(code, resp)
            } finally { c.disconnect() }
        } catch (_: Exception) { Pair(-1, "") }
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
