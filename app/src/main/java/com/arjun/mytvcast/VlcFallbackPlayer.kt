package com.arjun.mytvcast

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale

object VlcFallbackPlayer {
    private var activeDlg: Dialog? = null

    fun play(
        activity: Activity,
        title: String,
        candidateUrls: List<String>,
        userAgent: String,
        onCastToTv: () -> Unit,
        onOpenExternal: () -> Unit,
        onAllFailed: (String) -> Unit
    ) {
        val urls = candidateUrls.filter { it.isNotBlank() }.distinct()
        if (urls.isEmpty()) { onAllFailed("Koi valid URL nahi mila"); return }
        try { activeDlg?.dismiss() } catch (_: Exception) {}

        val handler = Handler(Looper.getMainLooper())
        val dlg = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
        val vlcLayout = VLCVideoLayout(activity).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        root.addView(vlcLayout)

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#B30F172A"))
            setPadding(24, 24, 24, 20)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        }
        val titleTv = TextView(activity).apply {
            text = "VLC Engine: $title"
            setTextColor(Color.WHITE); textSize = 14f; maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val statusTv = TextView(activity).apply {
            text = "Option 3 (Built-in VLC) load ho raha hai..."
            setTextColor(Color.parseColor("#38BDF8")); textSize = 13f
            setBackgroundColor(Color.parseColor("#99000000")); setPadding(24, 12, 24, 12)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }

        fun mkBtn(lbl: String, bg: String = "#1E293B", click: () -> Unit) = Button(activity).apply {
            text = lbl; isAllCaps = false; textSize = 12f
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor(bg))
            setPadding(18, 8, 18, 8)
            setOnClickListener { click() }
        }

        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#B30F172A"))
            setPadding(20, 14, 20, 22)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }
        val timeTv = TextView(activity).apply { text = "00:00 / 00:00"; setTextColor(Color.parseColor("#38BDF8")); gravity = Gravity.CENTER; textSize = 12f }
        val seekBar = SeekBar(activity).apply { max = 100 }
        val ctrlRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, 8, 0, 0) }

        var libVlc: LibVLC? = null
        var mp: MediaPlayer? = null
        var idx = 0
        var started = false
        var closed = false
        var dragging = false
        var controlsShown = true
        var startWatchdog: Runnable? = null

        fun fmt(ms: Long): String {
            val s = (ms / 1000L).coerceAtLeast(0L)
            return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
            else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
        }

        fun cleanup() {
            if (closed) return
            closed = true
            startWatchdog?.let { handler.removeCallbacks(it) }
            handler.removeCallbacksAndMessages(null)
            try { mp?.setEventListener(null) } catch (_: Exception) {}
            try { mp?.stop() } catch (_: Exception) {}
            try { mp?.detachViews() } catch (_: Exception) {}
            try { mp?.release() } catch (_: Exception) {}
            try { libVlc?.release() } catch (_: Exception) {}
            mp = null; libVlc = null
        }

        var startAtFn: ((Int) -> Unit)? = null
        fun tryNextOrFail(reason: String) {
            if (closed) return
            idx++
            if (idx < urls.size) {
                startAtFn?.invoke(idx)
            } else {
                cleanup()
                try { dlg.dismiss() } catch (_: Exception) {}
                onAllFailed(reason)
            }
        }

        lateinit var playBtn: Button
        fun startAt(i: Int) {
            if (closed) return
            started = false
            startWatchdog?.let { handler.removeCallbacks(it) }
            statusTv.visibility = View.VISIBLE
            statusTv.text = "VLC Engine (${i + 1}/${urls.size}) load ho raha hai..."
            try {
                val m = Media(libVlc, Uri.parse(urls[i])).apply {
                    setHWDecoderEnabled(true, false)
                    addOption(":network-caching=8000")
                    addOption(":http-reconnect"); addOption(":http-continuous")
                    if (userAgent.isNotBlank()) addOption(":http-user-agent=$userAgent")
                }
                mp?.media = m
                m.release()
                mp?.play()
                val wd = Runnable { if (!started && !closed) tryNextOrFail("VLC playback timeout") }
                startWatchdog = wd
                handler.postDelayed(wd, 16000)
            } catch (e: Exception) {
                tryNextOrFail(e.message ?: "VLC open failed")
            }
        }

        startAtFn = { startAt(it) }

        topBar.addView(titleTv)
        topBar.addView(mkBtn("Cast TV", "#0284C7") { cleanup(); dlg.dismiss(); onCastToTv() })
        topBar.addView(mkBtn("Close", "#DC2626") { cleanup(); dlg.dismiss() })

        playBtn = mkBtn("Pause", "#0284C7") {
            val p = mp ?: return@mkBtn
            if (p.isPlaying) { p.pause(); playBtn.text = "Play" } else { p.play(); playBtn.text = "Pause" }
        }
        ctrlRow.addView(mkBtn("-10s") { mp?.let { it.time = (it.time - 10000L).coerceAtLeast(0L) } })
        ctrlRow.addView(playBtn)
        ctrlRow.addView(mkBtn("+10s") { mp?.let { it.time = it.time + 10000L } })
        ctrlRow.addView(mkBtn("MX/VLC", "#334155") { cleanup(); dlg.dismiss(); onOpenExternal() })

        bottomBar.addView(timeTv)
        bottomBar.addView(seekBar)
        bottomBar.addView(ctrlRow)

        root.addView(topBar)
        root.addView(statusTv)
        root.addView(bottomBar)

        vlcLayout.setOnClickListener {
            controlsShown = !controlsShown
            val v = if (controlsShown) View.VISIBLE else View.GONE
            topBar.visibility = v; bottomBar.visibility = v
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) {
                if (u) { val d = mp?.length ?: 0L; if (d > 0) timeTv.text = "${fmt(p.toLong())}  / ${fmt(d)}" }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(sb: SeekBar?) { dragging = false; sb?.let { mp?.time = it.progress.toLong() } }
        })

        dlg.setContentView(root)
        dlg.setOnDismissListener { cleanup(); if (activeDlg == dlg) activeDlg = null }
        activeDlg = dlg
        dlg.show()

        try {
            val args = arrayListOf("--network-caching=8000", "--http-reconnect", "--no-drop-late-frames")
            libVlc = LibVLC(activity, args)
            mp = MediaPlayer(libVlc).apply {
                attachViews(vlcLayout, null, false, true)
                setEventListener { ev ->
                    activity.runOnUiThread {
                        if (closed) return@runOnUiThread
                        when (ev.type) {
                            MediaPlayer.Event.Playing -> {
                                started = true
                                startWatchdog?.let { handler.removeCallbacks(it) }
                                statusTv.visibility = View.GONE
                                playBtn.text = "Pause"
                            }
                            MediaPlayer.Event.Buffering -> {
                                if (!started) {
                                    statusTv.visibility = View.VISIBLE
                                    statusTv.text = "VLC Buffering ${ev.buffering.toInt()}%..."
                                }
                            }
                            MediaPlayer.Event.EncounteredError -> tryNextOrFail("VLC stream error")
                            MediaPlayer.Event.EndReached -> playBtn.text = "Play"
                        }
                    }
                }
            }
        } catch (e: Exception) {
            cleanup(); try { dlg.dismiss() } catch (_: Exception) {}
            onAllFailed("VLC init error: ${e.message}")
            return
        }

        val ticker = object : Runnable {
            override fun run() {
                if (closed) return
                val p = mp
                if (p != null && !dragging) {
                    val dur = p.length; val cur = p.time
                    if (dur > 0) {
                        seekBar.max = dur.toInt()
                        seekBar.progress = cur.toInt().coerceIn(0, dur.toInt())
                        timeTv.text = "${fmt(cur)}  / ${fmt(dur)}"
                    } else if (cur > 0) {
                        timeTv.text = "LIVE ${fmt(cur)}"
                    }
                }
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(ticker)
        startAt(0)
    }
}
