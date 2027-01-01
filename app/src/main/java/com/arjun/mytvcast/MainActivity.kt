package com.arjun.mytvcast

import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val bg = Executors.newCachedThreadPool()
    private val proxyServer = LocalProxyServer(8999)
    private val handler = Handler(Looper.getMainLooper())
    private var exoPlayer: ExoPlayer? = null
    private var selectedSource = "GDRIVE"
    private var isTouchLocked = false
    private var currentResizeIndex = 0
    private var tvStreamUrl: String? = null
    private var currentTitle = "Video"
    private var isSeeking = false

    private lateinit var homeContainer: View
    private lateinit var playerContainer: View
    private lateinit var playerView: PlayerView
    private lateinit var topControls: View
    private lateinit var centerControls: View
    private lateinit var bottomControls: View
    private lateinit var statusText: TextView
    private lateinit var urlInput: EditText
    private lateinit var cookieInput: EditText
    private lateinit var playerTitle: TextView
    private lateinit var btnPlayPause: Button
    private lateinit var seekBar: SeekBar

    private val pickLocalVideo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { tvStreamUrl = null; openExoPlayer(it.toString(), "Phone Gallery Video") }
    }

    private val tickSeek = object : Runnable {
        override fun run() {
            val p = exoPlayer
            if (p != null && !isSeeking && p.duration > 0) {
                seekBar.progress = ((p.currentPosition * 1000L) / p.duration).toInt().coerceIn(0, 1000)
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        homeContainer = findViewById(R.id.homeContainer)
        playerContainer = findViewById(R.id.playerContainer)
        playerView = findViewById(R.id.playerView)
        topControls = findViewById(R.id.topControls)
        centerControls = findViewById(R.id.centerControls)
        bottomControls = findViewById(R.id.bottomControls)
        statusText = findViewById(R.id.statusText)
        urlInput = findViewById(R.id.urlInput)
        cookieInput = findViewById(R.id.cookieInput)
        playerTitle = findViewById(R.id.playerTitle)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        seekBar = findViewById(R.id.seekBar)

        findViewById<Button>(R.id.btnGDrive).setOnClickListener { selectSource("GDRIVE", "Google Drive link paste karein") }
        findViewById<Button>(R.id.btnTeraBox).setOnClickListener { selectSource("TERABOX", "TeraBox share link paste karein") }
        findViewById<Button>(R.id.btnDropbox).setOnClickListener { selectSource("DROPBOX", "Dropbox share link paste karein") }
        findViewById<Button>(R.id.btnOneDrive).setOnClickListener { selectSource("ONEDRIVE", "OneDrive share link paste karein") }
        findViewById<Button>(R.id.btnWebDav).setOnClickListener { selectSource("WEBDAV", "WebDAV video URL paste karein") }
        findViewById<Button>(R.id.btnDirectUrl).setOnClickListener { selectSource("DIRECT", "MP4 / MKV / M3U8 link paste karein") }
        findViewById<Button>(R.id.btnLocalGallery).setOnClickListener { pickLocalVideo.launch("video/*") }
        findViewById<Button>(R.id.btnPlayNow).setOnClickListener { resolveAndPlay(false) }
        findViewById<Button>(R.id.btnCastDirect).setOnClickListener { resolveAndPlay(true) }

        findViewById<Button>(R.id.btnBack).setOnClickListener { closePlayer() }
        findViewById<Button>(R.id.btnCastOverlay).setOnClickListener { handoffToTv() }
        findViewById<Button>(R.id.btnRew).setOnClickListener { exoPlayer?.let { it.seekTo((it.currentPosition - 10000L).coerceAtLeast(0L)) } }
        findViewById<Button>(R.id.btnFwd).setOnClickListener { exoPlayer?.let { it.seekTo(it.currentPosition + 10000L) } }
        btnPlayPause.setOnClickListener {
            exoPlayer?.let {
                if (it.isPlaying) { it.pause(); btnPlayPause.text = "▶" }
                else { it.play(); btnPlayPause.text = "❚❚" }
            }
        }
        findViewById<Button>(R.id.btnAspect).setOnClickListener { toggleAspectRatio(it as Button) }
        findViewById<Button>(R.id.btnRotate).setOnClickListener {
            requestedOrientation = if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        findViewById<Button>(R.id.btnLock).setOnClickListener {
            isTouchLocked = !isTouchLocked; (it as Button).text = if (isTouchLocked) "Unlock" else "Lock"
            toast(if (isTouchLocked) "Touch Locked" else "Touch Unlocked")
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                exoPlayer?.let { if (it.duration > 0) it.seekTo((it.duration * (sb?.progress ?: 0)) / 1000L) }
                isSeeking = false
            }
        })
        playerView.setOnClickListener { if (!isTouchLocked) toggleControls() }
    }

    private fun selectSource(type: String, hint: String) {
        selectedSource = type; urlInput.hint = hint
        cookieInput.visibility = if (type == "TERABOX") View.VISIBLE else View.GONE
        statusText.text = "Selected: $type"
    }

    private fun resolveAndPlay(castOnly: Boolean) {
        val raw = urlInput.text.toString().trim()
        if (raw.isEmpty()) { toast("Pehle link paste karein!"); return }
        val cookie = cookieInput.text.toString().trim()
        statusText.text = "Link resolve ho raha hai..."
        bg.execute {
            try {
                val res = CloudResolver.resolve(raw, selectedSource, cookie)
                proxyServer.targetUrl = res.streamUrl
                proxyServer.targetCookie = res.cookie
                proxyServer.targetUserAgent = res.userAgent
                val phoneUrl = proxyServer.start()
                tvStreamUrl = proxyServer.getTvUrl()
                currentTitle = res.title
                runOnUiThread {
                    statusText.text = "Ready: ${res.title}"
                    if (castOnly) handoffToTv() else openExoPlayer(phoneUrl, res.title)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusText.text = "Error: ${e.message}"
                    toast(e.message ?: "Resolve failed")
                }
            }
        }
    }

    private fun openExoPlayer(url: String, title: String) {
        homeContainer.visibility = View.GONE
        playerContainer.visibility = View.VISIBLE
        playerTitle.text = title
        exoPlayer?.release()
        exoPlayer = ExoPlayer.Builder(this).build().also {
            playerView.player = it; it.setMediaItem(MediaItem.fromUri(url))
            it.prepare(); it.play()
        }
        btnPlayPause.text = "❚❚"
        handler.removeCallbacks(tickSeek); handler.post(tickSeek)
        scheduleHideControls()
    }

    private fun handoffToTv() {
        val posSec = (exoPlayer?.currentPosition ?: 0L) / 1000L
        exoPlayer?.pause(); btnPlayPause.text = "▶"
        val url = tvStreamUrl ?: run { toast("Pehle online link load karein."); return }
        toast("Samsung TV khoj rahe hain...")
        bg.execute {
            val devices = DlnaCaster.discoverTvDevices()
            runOnUiThread {
                if (devices.isEmpty()) { toast("Koi DLNA TV nahi mila. Ek hi Wi-Fi par rakhein."); return@runOnUiThread }
                val names = devices.map { it.name }.toTypedArray()
                AlertDialog.Builder(this).setTitle("TV Chunein (${posSec}s)")
                    .setItems(names) { _, i ->
                        bg.execute {
                            val ok = DlnaCaster.castAndPlay(devices[i], url, currentTitle, posSec)
                            runOnUiThread { toast(if (ok) "TV par cast ho gaya!" else "Cast failed.") }
                        }
                    }.show()
            }
        }
    }

    private fun toggleAspectRatio(btn: Button) {
        val modes = listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
            AspectRatioFrameLayout.RESIZE_MODE_FILL to "Stretch",
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Crop"
        )
        currentResizeIndex = (currentResizeIndex + 1) % modes.size
        playerView.resizeMode = modes[currentResizeIndex].first; btn.text = modes[currentResizeIndex].second
    }

    private val hideRun = Runnable {
        if (!isTouchLocked && playerContainer.visibility == View.VISIBLE) {
            topControls.visibility = View.GONE; centerControls.visibility = View.GONE; bottomControls.visibility = View.GONE
        }
    }

    private fun toggleControls() {
        val show = topControls.visibility != View.VISIBLE
        val v = if (show) View.VISIBLE else View.GONE
        topControls.visibility = v; centerControls.visibility = v; bottomControls.visibility = v
        if (show) scheduleHideControls()
    }

    private fun scheduleHideControls() { handler.removeCallbacks(hideRun); handler.postDelayed(hideRun, 3500) }

    private fun closePlayer() {
        handler.removeCallbacks(tickSeek); handler.removeCallbacks(hideRun)
        exoPlayer?.release(); exoPlayer = null
        playerContainer.visibility = View.GONE; homeContainer.visibility = View.VISIBLE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        exoPlayer?.release(); proxyServer.stop(); bg.shutdownNow()
    }
}
