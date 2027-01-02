package com.arjun.mytvcast

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object TvRemoteDialog {

    private var wakeLock: PowerManager.WakeLock? = null
    private var activeDialog: Dialog? = null
    private val io = Executors.newCachedThreadPool()

    fun acquireWakeLock(ctx: Context) {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = ctx.applicationContext
                .getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "MyTvCast:RemoteLock"
            )?.apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        } catch (_: Throwable) {}
    }

    fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {}
        wakeLock = null
    }

    fun show(
        activity: Activity,
        device: DlnaCaster.TvDevice,
        title: String,
        onStopped: () -> Unit
    ) {
        show(activity, device, title, null, "HD Stream (Chunking Active)", null, onStopped)
    }

    fun show(
        activity: Activity,
        device: DlnaCaster.TvDevice,
        title: String,
        proxy: LocalProxyServer? = null,
        sourceInfo: String = "HD Stream (Chunking Active)",
        onManageTv: (() -> Unit)? = null,
        onStopped: () -> Unit
    ) {
        try { activeDialog?.dismiss() } catch (_: Exception) {}
        acquireWakeLock(activity)

        val d = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()
        fun cardBg(fill: String, stroke: String, r: Int): GradientDrawable =
            GradientDrawable().apply {
                setColor(Color.parseColor(fill))
                setStroke(dp(1), Color.parseColor(stroke))
                cornerRadius = dp(r).toFloat()
            }
        fun circleBg(fill: String, stroke: String? = null): GradientDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(fill))
                if (stroke != null) setStroke(dp(1), Color.parseColor(stroke))
            }

        val dlg = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        activeDialog = dlg
        dlg.window?.apply {
            statusBarColor = Color.parseColor("#070B14")
            navigationBarColor = Color.parseColor("#070B14")
        }

        val scroll = ScrollView(activity).apply {
            setBackgroundColor(Color.parseColor("#070B14"))
            isFillViewport = true
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(22))
        }
        scroll.addView(root, ViewGroup.LayoutParams(-1, -2))

        val isDlna = device.controlUrl.startsWith("http")
        val alive = AtomicBoolean(true)
        val ui = Handler(Looper.getMainLooper())
        var curSec = 0L; var durSec = 0L
        var isPaused = false; var isMuted = false
        var draggingSeek = false; var draggingVol = false

        // 1) Top Bar
        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(14))
        }
        val btnBack = TextView(activity).apply {
            text = "\u276E"
            textSize = 22f; setTextColor(Color.WHITE)
            setPadding(dp(6), dp(4), dp(14), dp(4))
            setOnClickListener { dlg.dismiss() }
        }
        val hdrTitle = TextView(activity).apply {
            text = "My Cloud File"
            textSize = 20f; setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val btnCastTop = TextView(activity).apply {
            text = "\uD83D\uDCFA"
            textSize = 18f; gravity = Gravity.CENTER
            background = cardBg("#0C253D", "#0EA5E9", 10)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                if (onManageTv != null) { dlg.dismiss(); onManageTv.invoke() }
                else Toast.makeText(activity, "Connected: ${device.name}", Toast.LENGTH_SHORT).show()
            }
        }
        val btnInfo = TextView(activity).apply {
            text = "i"
            textSize = 14f; setTextColor(Color.parseColor("#CBD5E1"))
            setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            background = circleBg("#111827", "#334155")
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                leftMargin = dp(10)
            }
            setOnClickListener {
                val pInfo = if (proxy != null)
                    "\nTV URL: ${proxy.getBrowserUrl()}\nCode:${proxy.pairCode}" else ""
                Toast.makeText(
                    activity,
                    "TV: ${device.name}\nMode: ${if (isDlna) "DLNA + Proxy" else "TV Browser"}$pInfo",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        topBar.addView(btnBack); topBar.addView(hdrTitle)
        topBar.addView(btnCastTop); topBar.addView(btnInfo)
        root.addView(topBar)

        // 2) Auto-Connected TV Status Card
        val tvCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#101827", "#1F2E46", 16)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
            setOnClickListener {
                if (onManageTv != null) { dlg.dismiss(); onManageTv.invoke() }
                else Toast.makeText(activity, "${device.name} connected on Wi-Fi", Toast.LENGTH_SHORT).show()
            }
        }
        val dot = View(activity).apply {
            background = circleBg("#10B981", "#38BDF8")
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(12) }
        }
        val tvMeta = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        tvMeta.addView(TextView(activity).apply {
            text = "${device.name} \u2022 Auto-Connected"
            textSize = 14.5f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        tvMeta.addView(TextView(activity).apply {
            text = "Same Wi-Fi detected \u2022 Tap to Manage TV"
            textSize = 12f; setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(2), 0, 0)
        })
        val wifiBadge = TextView(activity).apply {
            text = "Wi-Fi"; textSize = 11f; setTextColor(Color.parseColor("#38BDF8"))
            setTypeface(null, Typeface.BOLD)
            background = cardBg("#0A1F33", "#1D4ED8", 8)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        tvCard.addView(dot); tvCard.addView(tvMeta); tvCard.addView(wifiBadge)
        root.addView(tvCard)

        // 3) Media Card
        val mediaCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#101827", "#1F2E46", 18)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) }
        }
        val art = TextView(activity).apply {
            text = "\u25B6"; textSize = 28f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#0EA5E9"), Color.parseColor("#1E3A8A"))
            ).apply { cornerRadius = dp(14).toFloat() }
            layoutParams = LinearLayout.LayoutParams(dp(74), dp(74)).apply { rightMargin = dp(14) }
        }
        val mCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        mCol.addView(TextView(activity).apply {
            text = title.ifBlank { "My Cloud File Media" }
            textSize = 16f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        mCol.addView(TextView(activity).apply {
            text = sourceInfo
            textSize = 12f; setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(3), 0, dp(8))
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        val statusPill = TextView(activity).apply {
            text = "\uD83D\uDCFA  Playing on TV"
            textSize = 12f; setTextColor(Color.parseColor("#E2E8F0"))
            background = cardBg("#172338", "#334155", 10)
            setPadding(dp(10), dp(5), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(-2, -2)
        }
        mCol.addView(statusPill)
        mediaCard.addView(art); mediaCard.addView(mCol)
        root.addView(mediaCard)

        // 4) Seekbar + Timestamps
        val seekBar = SeekBar(activity).apply {
            max = 1000; progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor("#0EA5E9"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#24344D"))
            thumbTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        val timeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(2), dp(6), dp(18))
        }
        val txtCur = TextView(activity).apply {
            text = "00:00"; textSize = 13f; setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val txtDur = TextView(activity).apply {
            text = "00:00"; textSize = 13f; setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.END
        }
        timeRow.addView(txtCur); timeRow.addView(txtDur)
        root.addView(seekBar); root.addView(timeRow)

        fun sendSeek(sec: Long) {
            val t = Math.max(0L, sec)
            curSec = t
            txtCur.text = fmt(t)
            if (durSec > 0L) seekBar.progress = ((t * 1000L) / durSec).toInt().coerceIn(0, 1000)
            io.execute {
                if (isDlna) DlnaCaster.seek(device, t)
                if (proxy?.isBrowserReceiverOnline() == true || !isDlna) {
                    proxy?.sendBrowserCommand("seek", t.toString())
                }
            }
        }

        // 5) Transport Controls Row (-30s, -10s, Play/Pause, +10s, +30s)
        val ctrlRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) }
        }
        fun mkSkip(label: String, delta: Long): LinearLayout {
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { sendSeek(curSec + delta) }
            }
            box.addView(TextView(activity).apply {
                text = if (delta < 0) "\u21BA" else "\u21BB"
                textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = circleBg("#131D2E", "#2D3F59")
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            })
            box.addView(TextView(activity).apply {
                text = label; textSize = 11.5f; setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, dp(5), 0, 0)
            })
            return box
        }
        val btnPlayPause = TextView(activity).apply {
            text = "\u275A\u275A"; textSize = 26f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#38BDF8"), Color.parseColor("#0284C7"))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), Color.parseColor("#7DD3FC"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(74), dp(74)).apply {
                leftMargin = dp(6); rightMargin = dp(6)
            }
            setOnClickListener {
                isPaused = !isPaused
                text = if (isPaused) "\u25B6" else "\u275A\u275A"
                statusPill.text = if (isPaused) "\u23F8  Paused on TV" else "\uD83D\uDCFA  Playing on TV"
                io.execute {
                    if (isPaused) {
                        if (isDlna) DlnaCaster.pause(device)
                        if (proxy?.isBrowserReceiverOnline() == true || !isDlna) proxy?.sendBrowserCommand("pause")
                    } else {
                        if (isDlna) DlnaCaster.play(device)
                        if (proxy?.isBrowserReceiverOnline() == true || !isDlna) proxy?.sendBrowserCommand("play")
                    }
                }
            }
        }
        ctrlRow.addView(mkSkip("-30s", -30)); ctrlRow.addView(mkSkip("-10s", -10))
        ctrlRow.addView(btnPlayPause)
        ctrlRow.addView(mkSkip("+10s", 10)); ctrlRow.addView(mkSkip("+30s", 30))
        root.addView(ctrlRow)

        // 6) Rewind to Start (00:00) & Stop Cast Row
        val actRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) }
        }
        val btnRewind = TextView(activity).apply {
            text = "\u23EA  Rewind to Start (00:00)"
            textSize = 13f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER; background = cardBg("#131C2D", "#2A3A54", 12)
            setPadding(dp(8), dp(13), dp(8), dp(13))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.15f).apply { rightMargin = dp(8) }
            setOnClickListener {
                isPaused = false
                btnPlayPause.text = "\u275A\u275A"
                statusPill.text = "\uD83D\uDCFA  Playing on TV"
                curSec = 0L; txtCur.text = "00:00"; seekBar.progress = 0
                io.execute {
                    if (isDlna) { DlnaCaster.seek(device, 0L); DlnaCaster.play(device) }
                    if (proxy?.isBrowserReceiverOnline() == true || !isDlna) {
                        proxy?.sendBrowserCommand("rewind")
                    }
                }
                Toast.makeText(activity, "Restarted from 00:00", Toast.LENGTH_SHORT).show()
            }
        }
        val btnStop = TextView(activity).apply {
            text = "\u23F9  Stop Cast"
            textSize = 13f; setTextColor(Color.parseColor("#FCA5A5")); setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER; background = cardBg("#22121A", "#7F1D1D", 12)
            setPadding(dp(8), dp(13), dp(8), dp(13))
            layoutParams = LinearLayout.LayoutParams(0, -2, 0.85f).apply { leftMargin = dp(4) }
            setOnClickListener {
                alive.set(false)
                io.execute {
                    if (isDlna) DlnaCaster.stop(device)
                    proxy?.sendBrowserCommand("stop")
                }
                releaseWakeLock()
                dlg.dismiss()
                onStopped()
            }
        }
        actRow.addView(btnRewind); actRow.addView(btnStop)
        root.addView(actRow)

        // 7) Bottom Control Panel + Real TV Volume Slider
        val botCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#101827", "#1F2E46", 18)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val tileRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        }
        fun mkTile(icon: String, label: String, onClick: (TextView, TextView) -> Unit): LinearLayout {
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            val ic = TextView(activity).apply {
                text = icon; textSize = 18f; setTextColor(Color.parseColor("#E2E8F0"))
                gravity = Gravity.CENTER
            }
            val lb = TextView(activity).apply {
                text = label; textSize = 11f; setTextColor(Color.parseColor("#94A3B8"))
                gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0)
            }
            col.addView(ic); col.addView(lb)
            col.setOnClickListener { onClick(ic, lb) }
            return col
        }

        val volBar = SeekBar(activity).apply {
            max = 100; progress = 50
            progressTintList = ColorStateList.valueOf(Color.parseColor("#0EA5E9"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#24344D"))
            thumbTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val volTxt = TextView(activity).apply {
            text = "50%"; textSize = 12f; setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(8), 0, 0, 0)
        }

        fun syncNow() {
            io.execute {
                val posPair = if (isDlna) DlnaCaster.getPositionInfo(device) else null
                val volVal = if (isDlna) DlnaCaster.getVolume(device) else null
                val useProxy = (posPair == null && proxy != null && proxy.isBrowserReceiverOnline())
                val pSec = if (useProxy) proxy!!.tvPosSec else (posPair?.first ?: curSec)
                val dSec = if (useProxy) proxy!!.tvDurSec else (posPair?.second ?: durSec)
                val vNow = volVal ?: if (useProxy) proxy!!.tvVol else null
                ui.post {
                    if (!alive.get()) return@post
                    if (!draggingSeek) {
                        curSec = pSec; durSec = dSec
                        txtCur.text = fmt(curSec); txtDur.text = fmt(durSec)
                        if (durSec > 0L) {
                            seekBar.progress = ((curSec * 1000L) / durSec).toInt().coerceIn(0, 1000)
                        }
                    }
                    if (!draggingVol && vNow != null) {
                        volBar.progress = vNow.coerceIn(0, 100)
                        volTxt.text = "${volBar.progress}%"
                    }
                }
            }
        }

        tileRow.addView(mkTile("\uD83D\uDD07", "Mute TV") { ic, lb ->
            isMuted = !isMuted
            ic.setTextColor(Color.parseColor(if (isMuted) "#38BDF8" else "#E2E8F0"))
            lb.text = if (isMuted) "Muted" else "Mute TV"
            io.execute {
                if (isDlna) DlnaCaster.setMute(device, isMuted)
                if (proxy?.isBrowserReceiverOnline() == true || !isDlna) proxy?.sendBrowserCommand("mute")
            }
        })
        tileRow.addView(mkTile("\uD83D\uDD04", "Sync TV") { _, _ ->
            syncNow()
            Toast.makeText(activity, "Synced with TV", Toast.LENGTH_SHORT).show()
        })
        tileRow.addView(mkTile("\uD83D\uDD12", "Lock OK") { ic, lb ->
            if (wakeLock?.isHeld == true) {
                releaseWakeLock()
                ic.setTextColor(Color.parseColor("#64748B")); lb.text = "Lock Off"
            } else {
                acquireWakeLock(activity)
                ic.setTextColor(Color.parseColor("#10B981")); lb.text = "Lock OK"
            }
        })
        tileRow.addView(mkTile("\uD83C\uDF10", "TV Code") { _, _ ->
            if (proxy != null) {
                val url = proxy.getBrowserUrl()
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("TV URL", url))
                Toast.makeText(
                    activity,
                    "TV URL copied: $url\nPairing Code: ${proxy.pairCode}",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(activity, "DLNA Direct Mode Active", Toast.LENGTH_SHORT).show()
            }
        })
        botCard.addView(tileRow)

        val volRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(10))
        }
        volRow.addView(TextView(activity).apply {
            text = "\uD83D\uDD09"; textSize = 18f; setPadding(0, 0, dp(8), 0)
        })
        volRow.addView(volBar); volRow.addView(volTxt)
        botCard.addView(volRow)

        botCard.addView(TextView(activity).apply {
            text = "TV Screen Active \u2022 Phone screen can lock safely"
            textSize = 11.5f; setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
        })
        root.addView(botCard)

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser && durSec > 0L) txtCur.text = fmt((durSec * p) / 1000L)
            }
            override fun onStartTrackingTouch(s: SeekBar?) { draggingSeek = true }
            override fun onStopTrackingTouch(s: SeekBar?) {
                draggingSeek = false
                if (durSec > 0L) sendSeek((durSec * (s?.progress ?: 0)) / 1000L)
            }
        })

        volBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) volTxt.text = "$p%"
            }
            override fun onStartTrackingTouch(s: SeekBar?) { draggingVol = true }
            override fun onStopTrackingTouch(s: SeekBar?) {
                draggingVol = false
                val v = s?.progress ?: 50
                io.execute {
                    if (isDlna) DlnaCaster.setVolume(device, v)
                    if (proxy?.isBrowserReceiverOnline() == true || !isDlna) {
                        proxy?.sendBrowserCommand("vol", v.toString())
                    }
                }
            }
        })

        val poller = object : Runnable {
            override fun run() {
                if (!alive.get()) return
                syncNow()
                ui.postDelayed(this, 1200L)
            }
        }
        dlg.setOnDismissListener {
            alive.set(false)
            ui.removeCallbacks(poller)
            if (activeDialog === dlg) activeDialog = null
        }

        dlg.setContentView(scroll)
        dlg.show()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        ui.post(poller)
    }

    private fun fmt(sec: Long): String {
        val s = Math.max(0L, sec)
        val h = s / 3600L; val m = (s % 3600L) / 60L; val r = s % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, r)
        else String.format(Locale.US, "%02d:%02d", m, r)
    }
}
