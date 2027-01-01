package com.arjun.mytvcast

import android.app.*
import android.content.Context
import android.graphics.Color
import android.os.*
import android.view.Gravity
import android.widget.*
import java.util.Locale
import kotlin.concurrent.thread

object TvRemoteDialog {
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeDialog: AlertDialog? = null

    fun releaseWakeLock() {
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        wakeLock = null
    }

    fun show(activity: Activity, device: DlnaCaster.TvDevice, title: String, onStopped: () -> Unit) {
        try {
            if (wakeLock?.isHeld != true) {
                val pm = activity.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyTVCast::TvProxyLock")?.apply { acquire(4 * 3600 * 1000L) }
            }
        } catch (_: Exception) {}
        activeDialog?.dismiss()

        val handler = Handler(Looper.getMainLooper())
        var isPlaying = true; var curSec = 0L; var durSec = 0L; var dragging = false; var polling = true
        fun fmt(s: Long) = if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60) else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)

        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(44, 30, 44, 20); setBackgroundColor(Color.parseColor("#0F172A")) }
        val infoTv = TextView(activity).apply { text = "TV: ${device.name}\n$title"; setTextColor(Color.WHITE); textSize = 15f }
        val tipTv = TextView(activity).apply { text = "Phone video band hai. Screen lock par bhi TV chalta rahega."; setTextColor(Color.parseColor("#94A3B8")); textSize = 12f; setPadding(0, 8, 0, 14) }
        val timeTv = TextView(activity).apply { text = "00:00 / 00:00"; setTextColor(Color.parseColor("#38BDF8")); gravity = Gravity.CENTER; textSize = 14f }
        val seekBar = SeekBar(activity).apply { max = 100 }
        fun mkBtn(lbl: String, bg: String = "#1E293B", click: () -> Unit) = Button(activity).apply {
            text = lbl; isAllCaps = false; setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor(bg))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(5, 4, 5, 4) }
            setOnClickListener { click() }
        }
        fun doSeek(sec: Long) {
            curSec = sec.coerceIn(0L, if (durSec > 0) durSec else Long.MAX_VALUE)
            timeTv.text = "${fmt(curSec)} /${fmt(durSec)}"
            thread { DlnaCaster.seek(device, curSec) }
        }
        val row1 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 14, 0, 8) }
        var toggleBtn: Button? = null
        toggleBtn = mkBtn("Pause", "#0284C7") {
            isPlaying = !isPlaying; toggleBtn?.text = if (isPlaying) "Pause" else "Play"
            thread { if (isPlaying) DlnaCaster.play(device) else DlnaCaster.pause(device) }
        }
        row1.addView(mkBtn("-30s") { doSeek(curSec - 30) }); row1.addView(mkBtn("-10s") { doSeek(curSec - 10) })
        row1.addView(toggleBtn); row1.addView(mkBtn("+10s") { doSeek(curSec + 10) }); row1.addView(mkBtn("+30s") { doSeek(curSec + 30) })

        val row2 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 8, 0, 4) }
        row2.addView(mkBtn("Stop TV", "#DC2626") { polling = false; releaseWakeLock(); thread { DlnaCaster.stop(device) }; activeDialog?.dismiss(); onStopped() })
        row2.addView(mkBtn("Hide Remote", "#334155") { polling = false; activeDialog?.dismiss(); Toast.makeText(activity, "TV chalta rahega. Screen band kar sakte hain.", Toast.LENGTH_SHORT).show() })

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) { if (u && durSec > 0) timeTv.text = "${fmt(p.toLong())} /${fmt(durSec)}" }
            override fun onStartTrackingTouch(sb: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(sb: SeekBar?) { dragging = false; if (durSec > 0 && sb != null) doSeek(sb.progress.toLong()) }
        })
        listOf(infoTv, tipTv, timeTv, seekBar, row1, row2).forEach { box.addView(it) }
        val dlg = AlertDialog.Builder(activity).setTitle("TV Cast Remote").setView(box).setCancelable(true).create()
        dlg.setOnDismissListener { polling = false }; activeDialog = dlg; dlg.show()

        val poll = object : Runnable {
            override fun run() {
                if (!polling || activity.isFinishing) return
                thread {
                    DlnaCaster.getPositionInfo(device)?.let { (c, d) ->
                        if (polling) activity.runOnUiThread {
                            if (!dragging) { curSec = c; durSec = d; if (d > 0) { seekBar.max = d.toInt(); seekBar.progress = c.toInt().coerceIn(0, d.toInt()) }; timeTv.text = "${fmt(c)} /${fmt(d)}" }
                        }
                    }
                }
                handler.postDelayed(this, 2000)
            }
        }
        handler.post(poll)
    }
}
