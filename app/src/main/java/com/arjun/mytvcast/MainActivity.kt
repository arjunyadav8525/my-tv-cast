package com.arjun.mytvcast

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private data class CloudMeta(val type: String, val name: String, val sub: String, val hint: String, val iconRes: Int)
    private data class ShortcutDef(val id: String, val label: String, val iconRes: Int)

    private val clouds = listOf(
        CloudMeta("GDRIVE", "Google Drive", "Public share link paste karein", "Google Drive link paste karein...", R.drawable.ic_gdrive),
        CloudMeta("TERABOX", "TeraBox", "Share link + optional ndus cookie", "TeraBox share link paste karein...", R.drawable.ic_terabox),
        CloudMeta("ONEDRIVE", "OneDrive", "OneDrive direct share link", "OneDrive link paste karein...", R.drawable.ic_onedrive),
        CloudMeta("DROPBOX", "Dropbox", "Dropbox share link paste karein", "Dropbox link paste karein...", R.drawable.ic_dropbox),
        CloudMeta("WEBDAV", "WebDAV / pCloud", "Direct WebDAV video URL", "WebDAV video URL paste karein...", R.drawable.ic_webdav),
        CloudMeta("DIRECT", "Direct URL / IPTV", "MP4 / MKV / M3U8 stream link", "Direct video URL paste karein...", R.drawable.ic_direct)
    )

    private val allShortcuts = listOf(
        ShortcutDef("rotate", "Rotate", R.drawable.ic_rotate),
        ShortcutDef("speed", "Speed", R.drawable.ic_speed),
        ShortcutDef("loop", "Loop", R.drawable.ic_loop),
        ShortcutDef("mute", "Mute", R.drawable.ic_mute),
        ShortcutDef("night", "Night Mode", R.drawable.ic_night),
        ShortcutDef("timer", "Sleep Timer", R.drawable.ic_timer),
        ShortcutDef("mirror", "Mirror", R.drawable.ic_mirror),
        ShortcutDef("flip_v", "V-Flip", R.drawable.ic_flip_v),
        ShortcutDef("ab", "A-B Repeat", R.drawable.ic_ab_repeat),
        ShortcutDef("bg_play", "Bg Play", R.drawable.ic_bg_play)
    )

    private val bg = Executors.newCachedThreadPool()
    private val proxyServer = LocalProxyServer(8999)
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("mytvcast_prefs", Context.MODE_PRIVATE) }

    private var exoPlayer: ExoPlayer? = null
    private var selectedSource = "GDRIVE"
    private var connectedTv: DlnaCaster.TvDevice? = null
    private var tvStreamUrl: String? = null
    private var currentTitle = "Video"
    private var currentMediaKind = "video"
    private var currentMimeType = "video/mp4"
    private var currentResizeIndex = 0
    private var isSeeking = false

    private var isTouchLocked = false
    private var shortcutsExpanded = false
    private var isLooping = false
    private var isMuted = false
    private var isNightMode = false
    private var isMirrored = false
    private var isVertFlipped = false
    private var isBackgroundPlay = false
    private var speedIndex = 2
    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    private var sleepTimerMin = 0
    private var abPointA: Long? = null
    private var abPointB: Long? = null
    private var enabledShortcuts = linkedSetOf<String>()

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var homeContainer: View
    private lateinit var playerContainer: View
    private lateinit var playerView: PlayerView
    private lateinit var nightModeOverlay: View
    private lateinit var playerTouchLayer: View
    private lateinit var gestureHud: View
    private lateinit var gestureHudTitle: TextView
    private lateinit var gestureHudSub: TextView
    private lateinit var btnUnlockFloat: ImageButton
    private lateinit var topControls: View
    private lateinit var centerControls: View
    private lateinit var bottomControls: View
    private lateinit var shortcutRow: LinearLayout

    private lateinit var statusText: TextView
    private lateinit var tvConnectedBadge: TextView
    private lateinit var btnHomeCast: ImageButton
    private lateinit var btnPlayerCast: ImageButton
    private lateinit var btnPlayerMuteTop: ImageButton
    private lateinit var activeCloudIcon: ImageView
    private lateinit var activeCloudTitle: TextView
    private lateinit var activeCloudSub: TextView
    private lateinit var urlInput: EditText
    private lateinit var cookieInput: EditText
    private lateinit var recentListContainer: LinearLayout
    private lateinit var txtProfileName: TextView
    private lateinit var txtProfileSub: TextView

    private lateinit var playerTitle: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var seekBar: SeekBar
    private lateinit var txtCurrentTime: TextView
    private lateinit var txtTotalTime: TextView
    private lateinit var txtSpeedBadge: TextView

    private val pickLocalVideo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            val title = getFileNameFromUri(it)
            val (kind, mime) = CloudResolver.detectMedia(title, contentResolver.getType(it) ?: "")
            proxyServer.targetUrl = null
            proxyServer.localUri = it
            proxyServer.contentResolver = applicationContext.contentResolver
            proxyServer.currentTitle = title
            proxyServer.currentMediaKind = kind
            proxyServer.currentMimeType = mime
            proxyServer.markUpdated()
            proxyServer.start()
            tvStreamUrl = proxyServer.getTvUrl()
            currentTitle = title
            currentMediaKind = kind
            currentMimeType = mime
            statusText.text = "Phone file ready: $title"
            if (kind == "image") openPhotoViewer(it, null, title) else openExoPlayer(it.toString(), title)
        }
    }

    private fun showLocalMediaPicker() {
        val opts = arrayOf("Video (MP4 / MKV)", "Photo (JPG / PNG / GIF)", "Music (MP3 / Audio)")
        val mimes = arrayOf("video/*", "image/*", "audio/*")
        AlertDialog.Builder(this).setTitle("Phone File Chunein").setItems(opts) { _, i ->
            pickLocalVideo.launch(mimes[i])
        }.show()
    }

    private fun openPhotoViewer(localUri: Uri?, remoteUrl: String?, title: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#050810"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val iv = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(380))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val info = TextView(this).apply {
            text = "Photo load ho rahi hai..."
            setTextColor(Color.parseColor("#22D3EE"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        box.addView(iv); box.addView(info)
        val dlg = AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("Cast to TV") { _, _ -> handoffToTv() }
            .setNegativeButton("Close", null).create()
        dlg.show()
        bg.execute {
            try {
                val bytes = if (localUri != null) contentResolver.openInputStream(localUri)?.use { it.readBytes() }
                    else java.net.URL(remoteUrl).openStream().use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                    var sample = 1
                    while (o.outWidth / sample > 1600 || o.outHeight / sample > 1600) sample *= 2
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                    runOnUiThread { if (dlg.isShowing) { iv.setImageBitmap(bmp); info.text = "TV par bhejne ke liye 'Cast to TV' dabayein" } }
                } else runOnUiThread { if (dlg.isShowing) info.text = "Photo load nahi ho saki" }
            } catch (_: Exception) { runOnUiThread { if (dlg.isShowing) info.text = "Photo preview error" } }
        }
    }

    private val tickSeek = object : Runnable {
        override fun run() {
            val p = exoPlayer
            if (p != null) {
                val dur = p.duration
                val pos = p.currentPosition
                if (abPointA != null && abPointB != null && pos >= abPointB!!) p.seekTo(abPointA!!)
                if (!isSeeking && dur > 0) {
                    seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                    txtCurrentTime.text = formatTime(pos)
                    txtTotalTime.text = formatTime(dur)
                }
            }
            handler.postDelayed(this, 350)
        }
    }

    private val hideControlsRun = Runnable {
        if (playerContainer.visibility == View.VISIBLE) {
            setControlsVisible(false)
            if (shortcutsExpanded) {
                shortcutsExpanded = false
                renderShortcutBar()
            }
        }
    }

    private val collapseShortcutsRun = Runnable {
        if (shortcutsExpanded) {
            shortcutsExpanded = false
            renderShortcutBar()
        }
    }

    private val hideHudRun = Runnable { gestureHud.visibility = View.GONE }
    private val hideUnlockRun = Runnable { btnUnlockFloat.visibility = View.GONE }
    private val sleepTimerRun = Runnable {
        sleepTimerMin = 0
        exoPlayer?.pause()
        btnPlayPause.setImageResource(R.drawable.ic_play)
        renderShortcutBar()
        toast("Sleep timer khatam: Video paused")
    }

    private val pickProfilePhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) try {
            contentResolver.openInputStream(uri)?.use { inp ->
                java.io.File(filesDir, "profile_avatar.jpg").outputStream().use { inp.copyTo(it) }
            }
            loadProfile(); toast("Profile photo updated")
        } catch (_: Exception) { toast("Photo load failed") }
    }
    private val cloudDocLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        val name = getFileNameFromUri(uri); val (kind, mime) = CloudResolver.detectMedia(name, contentResolver.getType(uri) ?: "")
        proxyServer.localUri = uri; proxyServer.contentResolver = contentResolver; proxyServer.targetUrl = null
        proxyServer.targetCookie = null; proxyServer.targetReferer = null; proxyServer.targetAuthHeader = null
        proxyServer.currentTitle = name; proxyServer.currentMediaKind = kind; proxyServer.currentMimeType = mime; proxyServer.markUpdated()
        val pUrl = proxyServer.start(); tvStreamUrl = proxyServer.getTvUrl(); currentTitle = name; currentMediaKind = kind; currentMimeType = mime
        android.app.AlertDialog.Builder(this).setTitle(name).setMessage("Cloud file ready hai. Kahan play karna hai?")
            .setPositiveButton("Play on Phone") { _, _ -> if (kind == "image") openPhotoViewer(uri, null, name) else openExoPlayer(pUrl, name) }
            .setNeutralButton("Cast to TV") { _, _ -> handoffToTv() }.setNegativeButton("Cancel", null).show()
    }
    private fun playFromCloudBrowser(t: String, u: String, ck: String, ref: String, auth: String, kind: String, mime: String, castOnly: Boolean) {
        proxyServer.localUri = null; proxyServer.targetUrl = u; proxyServer.targetCookie = ck.ifBlank { null }
        proxyServer.targetUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
        proxyServer.targetReferer = ref.ifBlank { null }; proxyServer.targetAuthHeader = auth.ifBlank { null }
        proxyServer.currentTitle = t; proxyServer.currentMediaKind = kind; proxyServer.currentMimeType = mime; proxyServer.markUpdated()
        val pUrl = proxyServer.start(); tvStreamUrl = proxyServer.getTvUrl(); currentTitle = t; currentMediaKind = kind; currentMimeType = mime
        statusText.text = "Ready: $t"
        val hdrs = buildMap<String, String> {
            val ua = proxyServer.targetUserAgent
            if (!ua.isNullOrBlank()) put("User-Agent", ua)
            if (ck.isNotBlank()) put("Cookie", ck)
            if (ref.isNotBlank()) put("Referer", ref)
            if (auth.isNotBlank()) put("Authorization", auth)
        }
        prepareFallback(u, pUrl, "", hdrs, mime, u.contains("tera", true) || ref.contains("tera", true))
        if (castOnly) handoffToTv() else if (kind == "image") openPhotoViewer(null, pUrl, t) else openExoPlayer(u, t, hdrs, mime, 1)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        loadProfile()
        loadEnabledShortcuts()
        setupHomeClicks()
        setupDrawerClicks()
        val applySafeInsets: (View) -> Unit = { v ->
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
                val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                val topPad = maxOf(bars.top, dp(32)) + dp(12)
                view.setPadding(view.paddingLeft, topPad, view.paddingRight, bars.bottom)
                insets
            }
            androidx.core.view.ViewCompat.requestApplyInsets(v)
        }
        applySafeInsets(homeContainer)
        initLanguageAndPermissions()
        applySafeInsets(findViewById(R.id.navDrawer))
        setupPlayerClicks()
        setupPlayerGestures()
        selectSource("GDRIVE")
        renderRecentHistory()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    drawerLayout.isDrawerOpen(GravityCompat.START) -> drawerLayout.closeDrawer(GravityCompat.START)
                    playerContainer.visibility == View.VISIBLE -> closePlayer()
                    else -> finish()
                }
            }
        })
        autoConnectTvOnLaunch()
    }

    private fun autoConnectTvOnLaunch() {
        bg.execute {
            try { proxyServer.start() } catch (_: Exception) {}
            AppUpdater.cleanupOldApks(applicationContext)
            val dev = DlnaCaster.autoDiscoverFirst(applicationContext)
            if (dev != null) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && connectedTv == null) {
                        connectedTv = dev
                        DlnaCaster.saveLastDevice(applicationContext, dev)
                        updateCastIcons()
                        toast("Auto-Connected: ${dev.name}")
                    }
                }
            }
        }
    }

    private fun bindViews() {
        drawerLayout = findViewById(R.id.drawerLayout)
        homeContainer = findViewById(R.id.homeContainer)
        playerContainer = findViewById(R.id.playerContainer)
        playerView = findViewById(R.id.playerView)
        nightModeOverlay = findViewById(R.id.nightModeOverlay)
        playerTouchLayer = findViewById(R.id.playerTouchLayer)
        gestureHud = findViewById(R.id.gestureHud)
        gestureHudTitle = findViewById(R.id.gestureHudTitle)
        gestureHudSub = findViewById(R.id.gestureHudSub)
        btnUnlockFloat = findViewById(R.id.btnUnlockFloat)
        topControls = findViewById(R.id.topControls)
        centerControls = findViewById(R.id.centerControls)
        bottomControls = findViewById(R.id.bottomControls)
        shortcutRow = findViewById(R.id.shortcutRow)

        statusText = findViewById(R.id.statusText)
        tvConnectedBadge = findViewById(R.id.tvConnectedBadge)
        btnHomeCast = findViewById(R.id.btnHomeCast)
        btnPlayerCast = findViewById(R.id.btnPlayerCast)
        btnPlayerMuteTop = findViewById(R.id.btnPlayerMuteTop)
        activeCloudIcon = findViewById(R.id.activeCloudIcon)
        activeCloudTitle = findViewById(R.id.activeCloudTitle)
        activeCloudSub = findViewById(R.id.activeCloudSub)
        urlInput = findViewById(R.id.urlInput)
        cookieInput = findViewById(R.id.cookieInput)
        recentListContainer = findViewById(R.id.recentListContainer)
        txtProfileName = findViewById(R.id.txtProfileName)
        txtProfileSub = findViewById(R.id.txtProfileSub)

        playerTitle = findViewById(R.id.playerTitle)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        seekBar = findViewById(R.id.seekBar)
        txtCurrentTime = findViewById(R.id.txtCurrentTime)
        txtTotalTime = findViewById(R.id.txtTotalTime)
        txtSpeedBadge = findViewById(R.id.txtSpeedBadge)
    }

    private fun setupHomeClicks() {
        findViewById<ImageButton>(R.id.btnDrawerMenu).setOnClickListener { drawerLayout.openDrawer(GravityCompat.START) }
        btnHomeCast.setOnClickListener { showTvPickerDialog(castCurrentAfterConnect = false) }
        findViewById<ImageButton>(R.id.btnPasteUrl).setOnClickListener { pasteFromClipboard() }
        findViewById<View>(R.id.btnPlayNow).setOnClickListener { resolveAndPlay(false) }
        findViewById<View>(R.id.btnCastDirect).setOnClickListener { resolveAndPlay(true) }

        findViewById<View>(R.id.tileGDrive).setOnClickListener { selectSource("GDRIVE") }
        findViewById<View>(R.id.tileTeraBox).setOnClickListener { selectSource("TERABOX") }
        findViewById<View>(R.id.tileOneDrive).setOnClickListener { selectSource("ONEDRIVE") }
        findViewById<View>(R.id.tileDropbox).setOnClickListener { selectSource("DROPBOX") }
        findViewById<View>(R.id.tileWebDav).setOnClickListener { selectSource("WEBDAV") }
        findViewById<View>(R.id.tileDirect).setOnClickListener { selectSource("DIRECT") }
        findViewById<View>(R.id.tileLocalFiles).setOnClickListener { showLocalMediaPicker() }
        findViewById<View>(R.id.tileScanTv).setOnClickListener { showTvPickerDialog(castCurrentAfterConnect = false) }
        findViewById<View>(R.id.tileRecent).setOnClickListener { showLanguageDialog(false) }
        findViewById<View>(R.id.btnClearHistory).setOnClickListener {
            prefs.edit().remove("recent_media").apply()
            renderRecentHistory()
            toast("Recent history clear ho gayi")
        }
    }

    private fun setupDrawerClicks() {
        findViewById<android.view.View>(R.id.navCloudFolders)?.setOnClickListener {
            drawerLayout.closeDrawers()
            CloudBrowser.open(this, prefs.getString("user_tb_ndus", "")?.trim().orEmpty(),
                { t, u, ck, ref, auth, kd, mm, co -> playFromCloudBrowser(t, u, ck, ref, auth, kd, mm, co) },
                { cloudDocLauncher.launch(arrayOf("video/*", "audio/*", "image/*")) },
                { openTeraBoxLoginDialog() }
            )
        }
        findViewById<android.view.View>(R.id.navCheckUpdates)?.setOnClickListener { v ->
            var p = v.parent
            while (p != null) {
                if (p is androidx.drawerlayout.widget.DrawerLayout) {
                    p.closeDrawers()
                    break
                }
                p = p.parent
            }
            AppUpdater.check(this, manual = true)
        }
        AppUpdater.check(this, manual = false)
        findViewById<View>(R.id.drawerProfileBox).setOnClickListener { editProfileDialog() }
        fun bindNav(id: Int, type: String) {
            findViewById<View>(id).setOnClickListener { selectSource(type); drawerLayout.closeDrawer(GravityCompat.START) }
        }
        bindNav(R.id.navGDrive, "GDRIVE")
        bindNav(R.id.navTeraBox, "TERABOX")
        bindNav(R.id.navOneDrive, "ONEDRIVE")
        bindNav(R.id.navDropbox, "DROPBOX")
        bindNav(R.id.navWebDav, "WEBDAV")
        bindNav(R.id.navDirect, "DIRECT")

        findViewById<View>(R.id.navPhoneFiles).setOnClickListener { drawerLayout.closeDrawer(GravityCompat.START); showLocalMediaPicker() }
        findViewById<View>(R.id.navRecentMedia).setOnClickListener { drawerLayout.closeDrawer(GravityCompat.START); renderRecentHistory(); toast("Recent Media refreshed") }
        findViewById<View>(R.id.navCastDevice).setOnClickListener { drawerLayout.closeDrawer(GravityCompat.START); showTvPickerDialog(castCurrentAfterConnect = false) }
        setupNewDrawerFeatures()
    }

    private fun setupPlayerClicks() {
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { closePlayer() }
        btnPlayerCast.setOnClickListener { handoffToTv() }
        btnPlayerMuteTop.setOnClickListener { toggleMute(); scheduleHideControls() }
        findViewById<ImageButton>(R.id.btnPlayerMore).setOnClickListener { showPlayerMoreMenu() }
        findViewById<ImageButton>(R.id.btnRew).setOnClickListener { seekBy(-10000L); scheduleHideControls() }
        findViewById<ImageButton>(R.id.btnFwd).setOnClickListener { seekBy(10000L); scheduleHideControls() }
        btnPlayPause.setOnClickListener { togglePlayPause(); scheduleHideControls() }

        findViewById<ImageButton>(R.id.btnLock).setOnClickListener {
            isTouchLocked = true
            setControlsVisible(false)
            btnUnlockFloat.visibility = View.VISIBLE
            handler.removeCallbacks(hideUnlockRun)
            handler.postDelayed(hideUnlockRun, 2500)
            toast("Touch Locked")
        }
        btnUnlockFloat.setOnClickListener {
            isTouchLocked = false
            btnUnlockFloat.visibility = View.GONE
            setControlsVisible(true)
            scheduleHideControls()
            toast("Touch Unlocked")
        }
        txtSpeedBadge.setOnClickListener { cycleSpeed(); scheduleHideControls() }
        findViewById<ImageButton>(R.id.btnAspect).setOnClickListener { toggleAspectRatio(); scheduleHideControls() }
        findViewById<ImageButton>(R.id.btnRotateBottom).setOnClickListener { toggleRotate(); scheduleHideControls() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = exoPlayer?.duration ?: 0L
                    if (dur > 0) txtCurrentTime.text = formatTime((dur * progress) / 1000L)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true; handler.removeCallbacks(hideControlsRun) }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                exoPlayer?.let { if (it.duration > 0) it.seekTo((it.duration * (sb?.progress ?: 0)) / 1000L) }
                isSeeking = false
                scheduleHideControls()
            }
        })
    }

    private fun setupPlayerGestures() {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var downX = 0f
        var downY = 0f
        var gestureMode = 0
        var startPos = 0L
        var pendingSeek = -1L
        var startBright = 0.5f
        var startVol = 0

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isTouchLocked) {
                    btnUnlockFloat.visibility = View.VISIBLE
                    handler.removeCallbacks(hideUnlockRun)
                    handler.postDelayed(hideUnlockRun, 2500)
                } else {
                    toggleControls()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (isTouchLocked) return true
                val w = playerTouchLayer.width.coerceAtLeast(1)
                when {
                    e.x < w * 0.35f -> seekBy(-10000L)
                    e.x > w * 0.65f -> seekBy(10000L)
                    else -> togglePlayPause()
                }
                return true
            }
        })

        playerTouchLayer.setOnTouchListener { v, ev ->
            detector.onTouchEvent(ev)
            if (isTouchLocked) return@setOnTouchListener true
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y
                    gestureMode = 0; pendingSeek = -1L
                    startPos = exoPlayer?.currentPosition ?: 0L
                    val curB = window.attributes.screenBrightness
                    startBright = if (curB < 0f) 0.5f else curB
                    startVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    val dy = downY - ev.y
                    if (gestureMode == 0 && (abs(dx) > 28f || abs(dy) > 28f)) {
                        gestureMode = when {
                            abs(dx) > abs(dy) -> 1
                            downX < v.width / 2f -> 2
                            else -> 3
                        }
                    }
                    when (gestureMode) {
                        1 -> {
                            val dur = exoPlayer?.duration ?: 0L
                            if (dur > 0) {
                                val deltaMs = ((dx / v.width.coerceAtLeast(1)) * 90000f).toLong()
                                pendingSeek = (startPos + deltaMs).coerceIn(0L, dur)
                                val sign = if (deltaMs >= 0) "+" else "-"
                                showHud(formatTime(pendingSeek), "[$sign${formatTime(abs(deltaMs))}]")
                            }
                        }
                        2 -> {
                            val lp = window.attributes
                            val nb = (startBright + dy / v.height.coerceAtLeast(1)).coerceIn(0.05f, 1.0f)
                            lp.screenBrightness = nb
                            window.attributes = lp
                            showHud("Brightness", "${(nb * 100).toInt()}%")
                        }
                        3 -> {
                            val maxV = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val deltaV = ((dy / v.height.coerceAtLeast(1)) * maxV * 1.4f).toInt()
                            val nv = (startVol + deltaV).coerceIn(0, maxV)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nv, 0)
                            showHud("Volume", "${(nv * 100) / maxV}%")
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (gestureMode == 1 && pendingSeek >= 0L) exoPlayer?.seekTo(pendingSeek)
                    gestureMode = 0
                }
            }
            true
        }
    }

    private fun selectSource(type: String) {
        selectedSource = type
        val meta = clouds.firstOrNull { it.type == type } ?: clouds.first()
        activeCloudIcon.setImageResource(meta.iconRes)
        activeCloudTitle.text = meta.name
        activeCloudSub.text = meta.sub
        urlInput.hint = meta.hint
        cookieInput.visibility = if (type == "TERABOX") View.VISIBLE else View.GONE
        statusText.text = "Selected: ${meta.name}"

        val navMap = mapOf(
            "GDRIVE" to R.id.navGDrive, "TERABOX" to R.id.navTeraBox,
            "ONEDRIVE" to R.id.navOneDrive, "DROPBOX" to R.id.navDropbox,
            "WEBDAV" to R.id.navWebDav, "DIRECT" to R.id.navDirect
        )
        navMap.forEach { (k, vid) ->
            findViewById<View>(vid).setBackgroundResource(if (k == type) R.drawable.bg_drawer_active else R.drawable.bg_tile_glass)
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        if (!txt.isNullOrBlank()) { urlInput.setText(txt); toast("Link paste ho gaya") }
        else toast("Clipboard khali hai")
    }

    private var fbDirectUrl: String = ""
    private var fbProxyUrl: String = ""
    private var fbRawUrl: String = ""
    private var fbHeaders: Map<String, String> = emptyMap()
    private var fbMime: String = ""
    private var fbIsTb: Boolean = false
    private var fbStage: Int = 1
    private var fbWatchdog: Runnable? = null

    private fun prepareFallback(direct: String, proxy: String, raw: String, hdrs: Map<String, String>, mime: String, isTb: Boolean) {
        fbDirectUrl = direct; fbProxyUrl = proxy; fbRawUrl = raw
        fbHeaders = hdrs; fbMime = mime; fbIsTb = isTb; fbStage = 1
    }

    private fun openExternalPlayer(url: String, title: String) {
        try {
            val i = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(android.net.Uri.parse(url), "video/*")
                putExtra("title", title)
            }
            startActivity(android.content.Intent.createChooser(i, "Open in MX Player / VLC"))
        } catch (_: Exception) { toast("Koi external video player nahi mila") }
    }

    private fun launchTeraBoxSniffer(raw: String, cookie: String, manualCookie: String, castOnly: Boolean) {
        if (isFinishing || isDestroyed) return
        statusText.text = "Smart Sniffer khul raha hai..."
        TeraBoxSniffer.sniff(this, raw, cookie) { t, u, ck, ref, ua, mime ->
            Regex("ndus=([^;\\s]+)").find(ck)?.let { m ->
                prefs.edit().putString("user_tb_ndus", "ndus=${m.groupValues[1]}").apply()
            }
            proxyServer.localUri = null
            proxyServer.targetUrl = u
            proxyServer.targetCookie = ck.ifBlank { null }
            proxyServer.targetUserAgent = ua
            proxyServer.targetReferer = ref
            proxyServer.targetAuthHeader = null
            proxyServer.currentTitle = t
            proxyServer.currentMediaKind = "video"
            proxyServer.currentMimeType = mime
            proxyServer.markUpdated()
            val pUrl = proxyServer.start()
            tvStreamUrl = proxyServer.getTvUrl()
            currentTitle = t; currentMediaKind = "video"; currentMimeType = mime
            val hdrs = buildMap<String, String> {
                if (ua.isNotBlank()) put("User-Agent", ua)
                if (ck.isNotBlank()) put("Cookie", ck)
                if (ref.isNotBlank()) put("Referer", ref)
            }
            saveRecentItem(t, raw, "TERABOX", manualCookie)
            statusText.text = "Ready: $t"
            prepareFallback(u, pUrl, raw, hdrs, mime, true)
            if (castOnly) handoffToTv() else openExoPlayer(u, t, hdrs, mime, 1)
        }
    }

    private fun triggerAutoFallback(title: String, reason: String) {
        fbWatchdog?.let { handler.removeCallbacks(it) }; fbWatchdog = null
        if (isFinishing || isDestroyed) return
        if (fbStage == 1 && fbProxyUrl.isNotBlank() && fbProxyUrl != fbDirectUrl) {
            toast("Option 1 fail -> Option 2 (Smart Proxy) try ho raha hai...")
            openExoPlayer(fbProxyUrl, title, emptyMap(), fbMime, 2)
            return
        }
        if (fbStage < 3) {
            fbStage = 3
            toast("Option 2 fail -> Option 3 (Built-in VLC Engine) chalu ho raha hai...")
            closePlayer()
            val vlcUrls = if (fbHeaders.containsKey("Cookie") || fbHeaders.containsKey("Authorization") || fbIsTb) {
                listOf(fbProxyUrl, fbDirectUrl)
            } else {
                listOf(fbDirectUrl, fbProxyUrl)
            }
            val ua = fbHeaders["User-Agent"] ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
            VlcFallbackPlayer.play(
                activity = this,
                title = title,
                candidateUrls = vlcUrls,
                userAgent = ua,
                onCastToTv = { handoffToTv() },
                onOpenExternal = { openExternalPlayer(fbProxyUrl.ifBlank { fbDirectUrl }, title) },
                onAllFailed = { vlcErr ->
                    if (fbIsTb && fbRawUrl.isNotBlank()) {
                        toast("Direct engines fail -> TeraBox Smart Sniffer khul raha hai...")
                        val ck = prefs.getString("user_tb_ndus", "")?.trim().orEmpty()
                        launchTeraBoxSniffer(fbRawUrl, ck, "", false)
                    } else if (!isFinishing && !isDestroyed) {
                        AlertDialog.Builder(this)
                            .setTitle("Playback Issue")
                            .setMessage("Teeno built-in engines fail hue ($vlcErr). Kya external MX/VLC me try karein?")
                            .setPositiveButton("Open in MX / VLC") { _, _ -> openExternalPlayer(fbProxyUrl.ifBlank { fbDirectUrl }, title) }
                            .setNegativeButton("Close", null)
                            .show()
                    }
                }
            )
        }
    }

    private fun resolveAndPlay(castOnly: Boolean) {
        val raw = urlInput.text.toString().trim()
        if (raw.isEmpty()) { toast("Pehle video link paste karein!"); return }
        val manualCookie = cookieInput.text.toString().trim()
        val cookie = manualCookie.ifEmpty { prefs.getString("user_tb_ndus", "")?.trim().orEmpty() }
        val isTb = selectedSource == "TERABOX" || raw.contains("terabox", true) || raw.contains("1024tera", true) || raw.contains("terashare", true) || raw.contains("nephobox", true)
        statusText.text = "Link resolve ho raha hai..."
        bg.execute {
            try {
                val res = CloudResolver.resolve(raw, selectedSource, cookie)
                val ref = if (isTb || res.streamUrl.contains("terabox", true) || res.streamUrl.contains("1024tera", true)) "https://www.1024terabox.com/" else null
                val isDirectIptv = (selectedSource == "DIRECT" || res.streamUrl.substringBefore("?").endsWith(".m3u8", true)) && !isTb && res.cookie.isNullOrBlank() && res.mediaKind != "image"
                proxyServer.localUri = null
                proxyServer.targetUrl = res.streamUrl
                proxyServer.targetCookie = res.cookie
                proxyServer.targetUserAgent = res.userAgent
                proxyServer.targetReferer = ref
                proxyServer.targetAuthHeader = null
                proxyServer.currentTitle = res.title
                proxyServer.currentMediaKind = res.mediaKind
                proxyServer.currentMimeType = res.mimeType
                proxyServer.markUpdated()
                val proxyUrl = proxyServer.start()
                tvStreamUrl = if (isDirectIptv) res.streamUrl else proxyServer.getTvUrl()
                currentTitle = res.title; currentMediaKind = res.mediaKind; currentMimeType = res.mimeType
                val hdrs = buildMap<String, String> {
                    if (res.userAgent.isNotBlank()) put("User-Agent", res.userAgent)
                    if (!res.cookie.isNullOrBlank()) put("Cookie", res.cookie)
                    if (!ref.isNullOrBlank()) put("Referer", ref)
                }
                runOnUiThread {
                    saveRecentItem(res.title, raw, selectedSource, manualCookie)
                    statusText.text = "Ready: ${res.title}"
                    prepareFallback(res.streamUrl, proxyUrl, raw, hdrs, res.mimeType, isTb)
                    if (castOnly) handoffToTv()
                    else if (res.mediaKind == "image") openPhotoViewer(null, proxyUrl, res.title)
                    else openExoPlayer(res.streamUrl, res.title, hdrs, res.mimeType, 1)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isTb && !isFinishing && !isDestroyed) {
                        launchTeraBoxSniffer(raw, cookie, manualCookie, castOnly)
                        return@runOnUiThread
                    }
                    val err = e.message ?: "Resolve failed"
                    statusText.text = "Error: $err"
                    if (!isFinishing && !isDestroyed) {
                        AlertDialog.Builder(this).setTitle("Link Error").setMessage(err).setPositiveButton("OK", null).show()
                    }
                }
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun openExoPlayer(
        url: String,
        title: String,
        headers: Map<String, String> = emptyMap(),
        mimeOverride: String? = null,
        stage: Int = 1
    ) {
        fbWatchdog?.let { handler.removeCallbacks(it) }; fbWatchdog = null
        fbStage = stage
        if (stage == 1 && url.startsWith("http://127.0.0.1")) {
            fbDirectUrl = url; fbProxyUrl = url; fbIsTb = false
        }
        homeContainer.visibility = View.GONE
        playerContainer.visibility = View.VISIBLE
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setFullscreen(true)

        playerTitle.text = if (stage == 2) "Proxy Mode: $title" else title
        isTouchLocked = false
        shortcutsExpanded = false
        abPointA = null; abPointB = null
        btnUnlockFloat.visibility = View.GONE
        updateCastIcons()
        renderShortcutBar()

        val ua = headers["User-Agent"]
            ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        val httpFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12000)
            .setReadTimeoutMs(18000)
            .setUserAgent(ua)
        val extraHdrs = headers.filterKeys { !it.equals("User-Agent", true) }.filterValues { it.isNotBlank() }
        if (extraHdrs.isNotEmpty()) httpFactory.setDefaultRequestProperties(extraHdrs)
        val dataFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, httpFactory)
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataFactory)

        exoPlayer?.release()
        var becameReady = false
        val wd = Runnable {
            if (!becameReady && playerContainer.visibility == View.VISIBLE) {
                triggerAutoFallback(title, "15s black-screen timeout")
            }
        }
        fbWatchdog = wd
        handler.postDelayed(wd, 15000)

        exoPlayer = ExoPlayer.Builder(this).setMediaSourceFactory(mediaSourceFactory).build().also {
            playerView.player = it
            val itemBuilder = MediaItem.Builder().setUri(url)
            val effMime = (mimeOverride ?: currentMimeType).lowercase()
            if (effMime.contains("mpegurl") || url.substringBefore("?").endsWith(".m3u8", true) || url.contains("/share/streaming", true) || url.contains("/api/streaming", true) || url.contains("type=m3u8", true)) {
                itemBuilder.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
            }
            it.setMediaItem(itemBuilder.build())
            it.repeatMode = if (isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            it.volume = if (isMuted) 0f else 1f
            it.setPlaybackSpeed(speeds[speedIndex])
            it.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    when (state) {
                        Player.STATE_BUFFERING -> playerTitle.text = if (stage == 2) "Proxy Loading... $title" else "Loading... $title"
                        Player.STATE_READY -> {
                            becameReady = true
                            fbWatchdog?.let { w -> handler.removeCallbacks(w) }; fbWatchdog = null
                            playerTitle.text = title
                        }
                        Player.STATE_ENDED -> { btnPlayPause.setImageResource(R.drawable.ic_play); setControlsVisible(true) }
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    val detail = error.cause?.message ?: error.message ?: "Unknown"
                    val msg = "Player Error (${error.errorCodeName}): $detail"
                    statusText.text = msg
                    triggerAutoFallback(title, msg)
                }
            })
            it.prepare()
            it.play()
        }
        btnPlayPause.setImageResource(R.drawable.ic_pause)
        setControlsVisible(true)
        handler.removeCallbacks(tickSeek)
        handler.post(tickSeek)
        scheduleHideControls()
    }

    private fun renderShortcutBar() {
        shortcutRow.removeAllViews()
        val activeList = allShortcuts.filter { enabledShortcuts.contains(it.id) }
        val visibleItems = if (shortcutsExpanded) activeList else activeList.take(5)
        visibleItems.forEach { sc ->
            shortcutRow.addView(buildShortcutView(sc.id, sc.label, sc.iconRes, isShortcutActive(sc.id), showLabel = shortcutsExpanded))
        }
        if (shortcutsExpanded) {
            shortcutRow.addView(buildShortcutView("customise", "Customise", R.drawable.ic_tune, false, showLabel = true))
            shortcutRow.addView(buildShortcutView("toggle_expand", "Less", R.drawable.ic_arrow_left, false, showLabel = true))
        } else {
            shortcutRow.addView(buildShortcutView("toggle_expand", "", R.drawable.ic_arrow_right, false, showLabel = false))
        }
    }

    private fun buildShortcutView(id: String, label: String, iconRes: Int, active: Boolean, showLabel: Boolean): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) }
        }
        val btn = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setBackgroundResource(if (active) R.drawable.bg_pill_btn_active else R.drawable.bg_pill_btn)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(iconRes)
            setOnClickListener { handleShortcutClick(id) }
        }
        box.addView(btn)
        if (showLabel && label.isNotEmpty()) {
            val tv = TextView(this).apply {
                text = label; textSize = 10f
                setTextColor(if (active) Color.parseColor("#93C5FD") else Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) }
            }
            box.addView(tv)
        }
        return box
    }

    private fun isShortcutActive(id: String): Boolean = when (id) {
        "speed" -> speeds[speedIndex] != 1.0f
        "loop" -> isLooping
        "mute" -> isMuted
        "night" -> isNightMode
        "timer" -> sleepTimerMin > 0
        "mirror" -> isMirrored
        "flip_v" -> isVertFlipped
        "ab" -> abPointA != null
        "bg_play" -> isBackgroundPlay
        else -> false
    }

    private fun handleShortcutClick(id: String) {
        scheduleHideControls()
        if (shortcutsExpanded && id != "toggle_expand") scheduleAutoCollapseShortcuts()
        when (id) {
            "toggle_expand" -> {
                shortcutsExpanded = !shortcutsExpanded
                renderShortcutBar()
                if (shortcutsExpanded) scheduleAutoCollapseShortcuts() else handler.removeCallbacks(collapseShortcutsRun)
                return
            }
            "rotate" -> toggleRotate()
            "speed" -> cycleSpeed()
            "loop" -> {
                isLooping = !isLooping
                exoPlayer?.repeatMode = if (isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                showHud("Loop", if (isLooping) "ON" else "OFF")
            }
            "mute" -> toggleMute()
            "night" -> {
                isNightMode = !isNightMode
                nightModeOverlay.visibility = if (isNightMode) View.VISIBLE else View.GONE
                showHud("Night Mode", if (isNightMode) "ON" else "OFF")
            }
            "timer" -> showSleepTimerDialog()
            "mirror" -> {
                isMirrored = !isMirrored
                playerView.videoSurfaceView?.scaleX = if (isMirrored) -1f else 1f
                showHud("Mirror Mode", if (isMirrored) "ON" else "OFF")
            }
            "flip_v" -> {
                isVertFlipped = !isVertFlipped
                playerView.videoSurfaceView?.scaleY = if (isVertFlipped) -1f else 1f
                showHud("Vertical Flip", if (isVertFlipped) "ON" else "OFF")
            }
            "ab" -> handleAbRepeat()
            "bg_play" -> {
                isBackgroundPlay = !isBackgroundPlay
                showHud("Background Play", if (isBackgroundPlay) "ON" else "OFF")
            }
            "customise" -> showCustomiseShortcutsDialog()
        }
        renderShortcutBar()
    }

    private fun scheduleAutoCollapseShortcuts() {
        handler.removeCallbacks(collapseShortcutsRun)
        handler.postDelayed(collapseShortcutsRun, 4500)
    }

    private fun showPlayerMoreMenu() {
        handler.removeCallbacks(hideControlsRun)
        val items = arrayOf(
            "Aspect Ratio",
            "Playback Speed (${speeds[speedIndex]}x)",
            "Sleep Timer (${if (sleepTimerMin > 0) "${sleepTimerMin}m" else "Off"})",
            "Night Mode (${if (isNightMode) "ON" else "OFF"})",
            "Background Play (${if (isBackgroundPlay) "ON" else "OFF"})",
            "Customise Shortcuts",
            "Cast to Smart TV"
        )
        AlertDialog.Builder(this)
            .setTitle("Player Controls")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> toggleAspectRatio()
                    1 -> cycleSpeed()
                    2 -> showSleepTimerDialog()
                    3 -> handleShortcutClick("night")
                    4 -> handleShortcutClick("bg_play")
                    5 -> showCustomiseShortcutsDialog()
                    6 -> handoffToTv()
                }
                scheduleHideControls()
            }
            .setOnCancelListener { scheduleHideControls() }
            .show()
    }

    private fun showCustomiseShortcutsDialog() {
        val labels = allShortcuts.map { it.label }.toTypedArray()
        val checked = BooleanArray(allShortcuts.size) { enabledShortcuts.contains(allShortcuts[it].id) }
        AlertDialog.Builder(this)
            .setTitle("Customise Shortcuts")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Save") { _, _ ->
                enabledShortcuts.clear()
                allShortcuts.forEachIndexed { idx, sc -> if (checked[idx]) enabledShortcuts.add(sc.id) }
                if (enabledShortcuts.isEmpty()) enabledShortcuts.add("rotate")
                prefs.edit().putStringSet("enabled_shortcuts", HashSet(enabledShortcuts)).apply()
                renderShortcutBar()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSleepTimerDialog() {
        val options = arrayOf("Off", "15 Minutes", "30 Minutes", "60 Minutes")
        val mins = intArrayOf(0, 15, 30, 60)
        AlertDialog.Builder(this)
            .setTitle("Sleep Timer")
            .setItems(options) { _, i ->
                sleepTimerMin = mins[i]
                handler.removeCallbacks(sleepTimerRun)
                if (sleepTimerMin > 0) {
                    handler.postDelayed(sleepTimerRun, sleepTimerMin * 60_000L)
                    showHud("Sleep Timer", "$sleepTimerMin min")
                } else {
                    showHud("Sleep Timer", "OFF")
                }
                renderShortcutBar()
            }.show()
    }

    private fun handleAbRepeat() {
        val pos = exoPlayer?.currentPosition ?: 0L
        when {
            abPointA == null -> {
                abPointA = pos; abPointB = null
                showHud("A-B Repeat", "Point A: ${formatTime(pos)}")
            }
            abPointB == null -> {
                if (pos > abPointA!! + 1000L) {
                    abPointB = pos
                    showHud("A-B Repeat", "${formatTime(abPointA!!)} → ${formatTime(pos)}")
                } else {
                    toast("Point B, Point A ke baad set karein")
                }
            }
            else -> {
                abPointA = null; abPointB = null
                showHud("A-B Repeat", "Cleared")
            }
        }
    }

    private fun showTvPickerDialog(castCurrentAfterConnect: Boolean) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }
        val scanRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pb = ProgressBar(this).apply { layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)) }
        val scanLabel = TextView(this).apply {
            text = "Scanning for DLNA Smart TVs..."
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(10), 0, 0, 0)
        }
        scanRow.addView(pb); scanRow.addView(scanLabel)
        wrap.addView(scanRow)

        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        wrap.addView(listBox)
        val bCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        val bTitle = TextView(this).apply { text = "Web Browser Cast (Offline Backup)"; setTextColor(Color.parseColor("#22D3EE")); textSize = 13f; setTypeface(null, android.graphics.Typeface.BOLD) }
        val bHint = TextView(this).apply { text = "TV scan mein na aaye to TV browser mein yeh link kholein (bina internet chalega):"; setTextColor(Color.parseColor("#CBD5E1")); textSize = 11.5f; setPadding(0, dp(4), 0, dp(6)) }
        val bUrl = TextView(this).apply { text = "Loading link..."; setTextColor(Color.WHITE); textSize = 13.5f; setTypeface(null, android.graphics.Typeface.BOLD); setPadding(0, 0, 0, dp(8)) }
        val bCopy = TextView(this).apply {
            text = "Copy TV Browser Link"; setTextColor(Color.parseColor("#050810")); setBackgroundColor(Color.parseColor("#22D3EE"))
            gravity = Gravity.CENTER; textSize = 12.5f; setTypeface(null, android.graphics.Typeface.BOLD); setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener {
                val u = bUrl.text.toString()
                if (u.startsWith("http")) {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("TV Link", u))
                    toast("Link copy ho gaya! TV browser mein kholein")
                }
            }
        }
        bCard.addView(bTitle); bCard.addView(bHint); bCard.addView(bUrl); bCard.addView(bCopy); wrap.addView(bCard)
        bg.execute { proxyServer.start(); val u = proxyServer.getBrowserUrl(); runOnUiThread { bUrl.text = u } }

        val builder = AlertDialog.Builder(this)
            .setTitle("Select a device to cast to")
            .setView(wrap)
            .setNegativeButton("Close", null)
            .setNeutralButton("Rescan", null)
        if (connectedTv != null) {
            builder.setPositiveButton("Disconnect") { _, _ ->
                connectedTv = null
                updateCastIcons()
                toast("TV disconnected")
            }
        }
        val dialog = builder.create()
        dialog.show()

        fun startScan() {
            pb.visibility = View.VISIBLE
            scanLabel.text = "Scanning Wi-Fi for Samsung / DLNA TV..."
            listBox.removeAllViews()
            bg.execute {
                val devices = DlnaCaster.discoverTvDevices(applicationContext)
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    pb.visibility = View.GONE
                    if (devices.isEmpty()) {
                        scanLabel.text = "Koi Smart TV nahi mila. Phone aur TV ek hi Wi-Fi par rakhein."
                    } else {
                        scanLabel.text = "${devices.size} device mila — connect karne ke liye tap karein:"
                        devices.forEach { dev ->
                            val row = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setBackgroundResource(R.drawable.bg_card)
                                setPadding(dp(12), dp(12), dp(12), dp(12))
                                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                    bottomMargin = dp(8)
                                }
                                setOnClickListener {
                                    connectedTv = dev
                                    updateCastIcons()
                                    dialog.dismiss()
                                    toast("Connected: ${dev.name}")
                                    if (castCurrentAfterConnect) castToDevice(dev)
                                }
                            }
                            val iv = ImageView(this).apply {
                                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                                setImageResource(R.drawable.ic_tv)
                            }
                            val tv = TextView(this).apply {
                                text = dev.name + if (connectedTv?.controlUrl == dev.controlUrl) "  (Connected)" else ""
                                setTextColor(Color.WHITE)
                                textSize = 14f
                                setPadding(dp(12), 0, 0, 0)
                            }
                            row.addView(iv); row.addView(tv)
                            listBox.addView(row)
                        }
                    }
                }
            }
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { startScan() }
        startScan()
    }

    private fun handoffToTv() {
        if (tvStreamUrl == null) { toast("Pehle koi video ya link load karein"); return }
        val dev = connectedTv
        if (dev != null) castToDevice(dev) else showTvPickerDialog(castCurrentAfterConnect = true)
    }

    private fun castToDevice(dev: DlnaCaster.TvDevice) {
        val url = tvStreamUrl ?: return
        val posSec = (exoPlayer?.currentPosition ?: 0L) / 1000L
        exoPlayer?.pause()
        btnPlayPause.setImageResource(R.drawable.ic_play)
        toast("${dev.name} par cast ho raha hai...")
        bg.execute {
            val ok = DlnaCaster.castAndPlay(dev, url, currentTitle, posSec, currentMediaKind, currentMimeType)
            runOnUiThread {
                if (ok) {
                    toast("${dev.name} par chal gaya!")
                    exoPlayer?.stop(); exoPlayer?.release(); exoPlayer = null
                    playerContainer.visibility = android.view.View.GONE; homeContainer.visibility = android.view.View.VISIBLE
                    drawerLayout.setDrawerLockMode(androidx.drawerlayout.widget.DrawerLayout.LOCK_MODE_UNLOCKED)
                    setFullscreen(false); window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    DlnaCaster.saveLastDevice(applicationContext, dev)
                    TvRemoteDialog.show(this@MainActivity, dev, currentTitle, proxyServer, "${currentMediaKind.uppercase()} • Chunking Active", { showTvPickerDialog(false) }) { connectedTv = null; updateCastIcons() }
                } else {
                    toast("Cast fail hua. Dobara TV select karein.")
                    connectedTv = null
                    updateCastIcons()
                }
            }
        }
    }

    private fun updateCastIcons() {
        val icon = if (connectedTv != null) R.drawable.ic_cast_connected else R.drawable.ic_cast
        btnHomeCast.setImageResource(icon)
        btnPlayerCast.setImageResource(icon)
        tvConnectedBadge.text = connectedTv?.let { "Connected: ${it.name}" } ?: "No TV connected"
        tvConnectedBadge.setTextColor(Color.parseColor(if (connectedTv != null) "#22D3EE" else "#94A3B8"))
    }

    private fun saveRecentItem(title: String, url: String, source: String, cookie: String) {
        val arr = try { JSONArray(prefs.getString("recent_media", "[]")) } catch (_: Exception) { JSONArray() }
        val updated = JSONArray()
        updated.put(JSONObject().apply {
            put("title", title); put("url", url); put("source", source); put("cookie", cookie)
        })
        for (i in 0 until arr.length()) {
            if (updated.length() >= 12) break
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("url") != url) updated.put(item)
        }
        prefs.edit().putString("recent_media", updated.toString()).apply()
        renderRecentHistory()
    }

    private fun renderRecentHistory() {
        recentListContainer.removeAllViews()
        val arr = try { JSONArray(prefs.getString("recent_media", "[]")) } catch (_: Exception) { JSONArray() }
        if (arr.length() == 0) {
            val empty = TextView(this).apply {
                text = "Abhi koi recent video nahi hai"
                setTextColor(Color.parseColor("#64748B"))
                textSize = 12f
                setPadding(dp(4), dp(6), dp(4), dp(12))
            }
            recentListContainer.addView(empty)
            return
        }
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val title = item.optString("title", "Video")
            val url = item.optString("url", "")
            val src = item.optString("source", "DIRECT")
            val ck = item.optString("cookie", "")
            val meta = clouds.firstOrNull { it.type == src } ?: clouds.last()

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding(dp(12), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    selectSource(src); urlInput.setText(url); cookieInput.setText(ck)
                    resolveAndPlay(false)
                }
            }
            val icon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                setImageResource(meta.iconRes)
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(10); marginEnd = dp(8)
                }
            }
            val tvTitle = TextView(this).apply { text = title; setTextColor(Color.WHITE); textSize = 13f; isSingleLine = true }
            val tvSub = TextView(this).apply { text = "${meta.name} • $url"; setTextColor(Color.parseColor("#94A3B8")); textSize = 11f; isSingleLine = true }
            col.addView(tvTitle); col.addView(tvSub)
            val castBtn = ImageButton(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                setBackgroundColor(Color.TRANSPARENT)
                setImageResource(R.drawable.ic_cast)
                setOnClickListener {
                    selectSource(src); urlInput.setText(url); cookieInput.setText(ck)
                    resolveAndPlay(true)
                }
            }
            card.addView(icon); card.addView(col); card.addView(castBtn)
            recentListContainer.addView(card)
        }
    }

    private fun loadProfile() {
        txtProfileName.text = prefs.getString("profile_name", "Arjun")
        txtProfileSub.text = prefs.getString("profile_sub", "My Cloud File • Tap to edit")
        val f = java.io.File(filesDir, "profile_avatar.jpg")
        findViewById<ImageView>(R.id.imgProfileAvatar)?.let { iv ->
            if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.absolutePath)?.let { iv.setImageBitmap(it) }
            else iv.setImageResource(R.drawable.ic_profile)
        }
    }

    private fun editProfileDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(6)) }
        val etName = EditText(this).apply { hint = "Your Name"; setText(txtProfileName.text) }
        val etSub = EditText(this).apply { hint = "Tagline / Subtitle"; setText(txtProfileSub.text) }
        val hasTb = !prefs.getString("user_tb_ndus", "").isNullOrBlank()
        val tbSt = TextView(this).apply {
            text = if (hasTb) "TeraBox: Personal Account Connected" else "TeraBox: Default Shared Active (Login optional)"
            setTextColor(Color.parseColor(if (hasTb) "#22D3EE" else "#94A3B8")); textSize = 12.5f; setPadding(0, dp(12), 0, dp(6))
        }
        val btnTb = TextView(this).apply {
            text = if (hasTb) "Logout My TeraBox (Use Default)" else "Add / Login My TeraBox Account"
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor(if (hasTb) "#B91C1C" else "#0891B2"))
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, android.graphics.Typeface.BOLD); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val btnLang = TextView(this).apply {
            text = LangManager.t(currentLang(), "change_lang")
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#334155"))
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        val btnPhoto = TextView(this).apply {
            text = LangManager.t(currentLang(), "change_photo")
            setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#0284C7"))
            gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        box.addView(etName); box.addView(etSub); box.addView(btnPhoto); box.addView(tbSt); box.addView(btnTb); box.addView(btnLang)
        val btnGDrive = TextView(this).apply {
        text = if (prefs.getString("gdrive_oauth_token", null).isNullOrBlank()) "Google Drive Login (Token)" else "Google Drive Connected (Tap to Edit)"
        setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#1D4ED8"))
        gravity = Gravity.CENTER; textSize = 13f; setTypeface(null, android.graphics.Typeface.BOLD)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        setOnClickListener {
            val input = EditText(this@MainActivity).apply {
                hint = "Paste Google Drive OAuth Bearer token (or blank to clear)"
                setText(prefs.getString("gdrive_oauth_token", "") ?: "")
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Google Drive Account")
                .setView(input)
                .setPositiveButton("Save") { _, _ ->
                    val tok = input.text.toString().trim().removePrefix("Bearer ").trim().ifBlank { null }
                    prefs.edit().putString("gdrive_oauth_token", tok).apply()
                    CloudResolver.gdriveAccessToken = tok
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
    box.addView(btnGDrive)
        val dlg = AlertDialog.Builder(this).setTitle("Profile & TeraBox").setView(box)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("profile_name", etName.text.toString().trim().ifEmpty { "Arjun" })
                    .putString("profile_sub", etSub.text.toString().trim().ifEmpty { "My Cloud File" }).apply()
                loadProfile()
            }.setNegativeButton("Cancel", null).create()
        btnTb.setOnClickListener {
            dlg.dismiss()
            if (hasTb) {
                prefs.edit().remove("user_tb_ndus").apply()
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                toast("TeraBox logout! Wapas default key par chalega")
            } else openTeraBoxLoginDialog()
        }
        btnLang.setOnClickListener { dlg.dismiss(); showLanguageDialog(false) }
        btnPhoto.setOnClickListener { dlg.dismiss(); pickProfilePhoto.launch("image/*") }
        dlg.show()
    }

    private fun openTeraBoxLoginDialog() {
        val cm = android.webkit.CookieManager.getInstance(); cm.setAcceptCookie(true)
        var dlgRef: AlertDialog? = null
        fun checkCk(): Boolean {
            for (u in listOf("https://www.1024terabox.com", "https://1024terabox.com", "https://dm.1024terabox.com", "https://www.terabox.com", "https://www.terabox.app")) {
                val m = Regex("ndus=([^;\\s]+)").find(cm.getCookie(u) ?: continue)
                if (m != null && m.groupValues[1].isNotBlank()) {
                    prefs.edit().putString("user_tb_ndus", "ndus=${m.groupValues[1]}").apply()
                    toast("TeraBox Connected! Ab aapka account use hoga")
                    refreshCloudBadges(); dlgRef?.dismiss(); return true
                }
            }
            return false
        }
        val wv = android.webkit.WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(460))
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
            settings.useWideViewPort = true; settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true; settings.displayZoomControls = false
            cm.setAcceptThirdPartyCookies(this, true)
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: android.webkit.WebView?, url: String?) { checkCk() }
            }
            loadUrl("https://www.1024terabox.com/main")
        }
        val dlg = AlertDialog.Builder(this).setTitle("TeraBox Login (Auto Save)").setView(wv)
            .setPositiveButton("Done / Check", null).setNegativeButton("Cancel", null).create()
        dlgRef = dlg
        dlg.setOnShowListener {
            dlg.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                if (!checkCk()) toast("Login karke dobara 'Done / Check' dabayein")
            }
        }
        dlg.show()
    }

    private fun loadEnabledShortcuts() {
        val saved = prefs.getStringSet("enabled_shortcuts", null)
        enabledShortcuts.clear()
        if (saved.isNullOrEmpty()) allShortcuts.forEach { enabledShortcuts.add(it.id) }
        else enabledShortcuts.addAll(saved)
    }

    private fun togglePlayPause() {
        exoPlayer?.let {
            if (it.isPlaying) { it.pause(); btnPlayPause.setImageResource(R.drawable.ic_play) }
            else { it.play(); btnPlayPause.setImageResource(R.drawable.ic_pause) }
        }
    }

    private fun seekBy(deltaMs: Long) {
        exoPlayer?.let {
            val dur = it.duration.coerceAtLeast(0L)
            val target = (it.currentPosition + deltaMs).coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
            it.seekTo(target)
            val sign = if (deltaMs >= 0) "+" else "-"
            showHud(formatTime(target), "[$sign${abs(deltaMs) / 1000}s]")
        }
    }

    private fun toggleMute() {
        isMuted = !isMuted
        exoPlayer?.volume = if (isMuted) 0f else 1f
        btnPlayerMuteTop.setImageResource(if (isMuted) R.drawable.ic_mute else R.drawable.ic_volume)
        showHud("Audio", if (isMuted) "Muted" else "Unmuted")
    }

    private fun cycleSpeed() {
        speedIndex = (speedIndex + 1) % speeds.size
        val sp = speeds[speedIndex]
        exoPlayer?.setPlaybackSpeed(sp)
        txtSpeedBadge.text = "${sp}x"
        showHud("Speed", "${sp}x")
    }

    private fun toggleAspectRatio() {
        val modes = listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit to Screen",
            AspectRatioFrameLayout.RESIZE_MODE_FILL to "Stretch",
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Crop / Fill"
        )
        currentResizeIndex = (currentResizeIndex + 1) % modes.size
        playerView.resizeMode = modes[currentResizeIndex].first
        showHud("Aspect Ratio", modes[currentResizeIndex].second)
    }

    private fun toggleRotate() {
        requestedOrientation = if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    }

    private fun setControlsVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        topControls.visibility = v
        centerControls.visibility = v
        bottomControls.visibility = v
    }

    private fun toggleControls() {
        val show = topControls.visibility != View.VISIBLE
        setControlsVisible(show)
        if (show) scheduleHideControls() else handler.removeCallbacks(hideControlsRun)
    }

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsRun)
        handler.postDelayed(hideControlsRun, 3500)
    }

    private fun showHud(title: String, sub: String) {
        gestureHudTitle.text = title
        gestureHudSub.text = sub
        gestureHud.visibility = View.VISIBLE
        handler.removeCallbacks(hideHudRun)
        handler.postDelayed(hideHudRun, 900)
    }

    private fun setFullscreen(enable: Boolean) {
        val ctrl = WindowCompat.getInsetsController(window, window.decorView)
        if (enable) {
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            ctrl.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun closePlayer() {
        fbWatchdog?.let { handler.removeCallbacks(it) }; fbWatchdog = null
        handler.removeCallbacks(tickSeek)
        handler.removeCallbacks(hideControlsRun)
        handler.removeCallbacks(collapseShortcutsRun)
        handler.removeCallbacks(sleepTimerRun)
        sleepTimerMin = 0
        exoPlayer?.release(); exoPlayer = null
        playerContainer.visibility = View.GONE
        homeContainer.visibility = View.VISIBLE
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setFullscreen(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    private fun getFileNameFromUri(uri: Uri): String {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
            } ?: "Phone Video"
        } catch (_: Exception) { "Phone Video" }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onStop() {
        super.onStop()
        if (!isBackgroundPlay && exoPlayer?.isPlaying == true) {
            exoPlayer?.pause()
            btnPlayPause.setImageResource(R.drawable.ic_play)
        }
    }

    override fun onDestroy() {
        TvRemoteDialog.releaseWakeLock()
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        exoPlayer?.release()
        proxyServer.stop()
        bg.shutdownNow()
    }

    private fun currentLang(): String = prefs.getString("app_lang", "hinglish") ?: "hinglish"

    private fun applyAppLanguage(code: String) {
        prefs.edit().putString("app_lang", code).apply()
        LangManager.applyToTree(findViewById(android.R.id.content), code); refreshCloudBadges()
    }

    private fun initLanguageAndPermissions() {
        val saved = prefs.getString("app_lang", null)
        if (saved.isNullOrBlank()) {
            showLanguageDialog(true)
        } else {
            LangManager.applyToTree(findViewById(android.R.id.content), saved); refreshCloudBadges()
            requestAppPermissionsIfNeeded()
        }
    }

    private fun showLanguageDialog(firstRun: Boolean) {
        val labels = LangManager.languages.map { it.label }.toTypedArray()
        val curIdx = LangManager.languages.indexOfFirst { it.code == currentLang() }.coerceAtLeast(0)
        val b = AlertDialog.Builder(this)
            .setTitle(LangManager.t(currentLang(), "pick_lang"))
            .setSingleChoiceItems(labels, curIdx) { d, which ->
                val chosen = LangManager.languages[which].code
                applyAppLanguage(chosen)
                d.dismiss()
                if (firstRun) requestAppPermissionsIfNeeded()
            }
        if (firstRun) b.setCancelable(false) else b.setNegativeButton("Cancel", null)
        b.show()
    }

    private fun requestAppPermissionsIfNeeded() {
        val need = mutableListOf<String>()
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            need.add(android.Manifest.permission.POST_NOTIFICATIONS)
            need.add(android.Manifest.permission.READ_MEDIA_VIDEO)
            need.add(android.Manifest.permission.READ_MEDIA_IMAGES)
            need.add(android.Manifest.permission.READ_MEDIA_AUDIO)
            need.add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            need.add(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = need.filter {
            androidx.core.content.ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty() || prefs.getBoolean("perms_asked_v22", false)) return
        prefs.edit().putBoolean("perms_asked_v22", true).apply()
        val lg = currentLang()
        AlertDialog.Builder(this)
            .setTitle(LangManager.t(lg, "perm_title"))
            .setMessage(LangManager.t(lg, "perm_msg"))
            .setPositiveButton(LangManager.t(lg, "allow")) { _, _ ->
                androidx.core.app.ActivityCompat.requestPermissions(this, missing.toTypedArray(), 202)
            }
            .setNegativeButton(LangManager.t(lg, "later"), null)
            .show()
    }


    // HLS_QUALITY_SWITCH_V27
    private fun applyHlsQuality(player: androidx.media3.exoplayer.ExoPlayer?, maxHeight: Int?) {
        player ?: return
        val b = player.trackSelectionParameters.buildUpon()
        if (maxHeight == null) {
            b.clearVideoSizeConstraints()
        } else {
            b.setMaxVideoSizeSd()
            b.setMaxVideoSize(Int.MAX_VALUE, maxHeight)
        }
        player.trackSelectionParameters = b.build()
    }



    override fun onResume() {
        super.onResume()
        refreshCloudBadges()
    }

    private fun setupNewDrawerFeatures() {
        findViewById<View>(R.id.navChangeLang)?.setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START); showLanguageDialog(false)
        }
        findViewById<View>(R.id.btnOpenDirect)?.setOnClickListener {
            selectSource("DIRECT"); drawerLayout.closeDrawer(GravityCompat.START)
        }
        val map = listOf(
            Triple(R.id.btnLoginGDrive, "gdrive", Pair("Google Drive", "https://drive.google.com/drive/my-drive")),
            Triple(R.id.btnLoginTeraBox, "terabox", Pair("TeraBox", "https://www.1024terabox.com/main")),
            Triple(R.id.btnLoginOneDrive, "onedrive", Pair("OneDrive", "https://onedrive.live.com/")),
            Triple(R.id.btnLoginDropbox, "dropbox", Pair("Dropbox", "https://www.dropbox.com/home")),
            Triple(R.id.btnLoginWebDav, "webdav", Pair("WebDAV", ""))
        )
        map.forEach { (id, key, info) ->
            findViewById<View>(id)?.setOnClickListener {
                drawerLayout.closeDrawer(GravityCompat.START)
                when (key) {
                    "terabox" -> if (CloudBrowser.isConnected(this, key)) showCloudLoginLogoutDialog(info.first, key, info.second) else openTeraBoxLoginDialog()
                    "webdav" -> CloudBrowser.openWebDavPrompt(this) { t, u, ck, ref, auth, kd, mm, co -> playFromCloudBrowser(t, u, ck, ref, auth, kd, mm, co) }
                    else -> if (CloudBrowser.isConnected(this, key)) showCloudLoginLogoutDialog(info.first, key, info.second) else openCloudWebLogin(info.first, key, info.second)
                }
            }
        }
        findViewById<View>(R.id.btnSubmitFeedback)?.setOnClickListener {
            val et = findViewById<EditText>(R.id.etFeedback) ?: return@setOnClickListener
            val msg = et.text.toString().trim()
            if (msg.isEmpty()) { toast("Please write your feedback first"); return@setOnClickListener }
            val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_SUBJECT, "My Cloud File v2.9.4 Feedback")
                putExtra(android.content.Intent.EXTRA_TEXT, "App: My Cloud File v2.9.4\nDevice: ${android.os.Build.MODEL}\n\n$msg")
            }
            et.setText(""); drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(android.content.Intent.createChooser(i, "Send Feedback"))
        }
        refreshCloudBadges()
    }

    private fun refreshCloudBadges() {
        val lg = currentLang()
        listOf(
            R.id.btnLoginGDrive to "gdrive", R.id.btnLoginTeraBox to "terabox",
            R.id.btnLoginOneDrive to "onedrive", R.id.btnLoginDropbox to "dropbox",
            R.id.btnLoginWebDav to "webdav"
        ).forEach { (id, key) ->
            val tv = findViewById<TextView>(id) ?: return@forEach
            val ok = CloudBrowser.isConnected(this, key)
            tv.text = LangManager.t(lg, if (ok) "connected" else "login")
            tv.setBackgroundResource(if (ok) R.drawable.bg_btn_connected else R.drawable.bg_btn_blue)
        }
    }

    private fun openCloudWebLogin(name: String, key: String, url: String) {
        val cm = android.webkit.CookieManager.getInstance(); cm.setAcceptCookie(true)
        var dlgRef: AlertDialog? = null
        val wv = android.webkit.WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(460))
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            cm.setAcceptThirdPartyCookies(this, true)
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(v: android.webkit.WebView?, u: String?) {
                    CloudBrowser.syncServiceCookies(this@MainActivity, key); refreshCloudBadges()
                }
            }
            loadUrl(url)
        }
        val dlg = AlertDialog.Builder(this).setTitle("$name Login").setView(wv)
            .setPositiveButton("Done") { _, _ ->
                CloudBrowser.syncServiceCookies(this, key); refreshCloudBadges()
                toast(if (CloudBrowser.isConnected(this, key)) "$name Connected!" else "$name cookies checked")
            }.setNegativeButton("Cancel", null).create()
        dlgRef = dlg
        dlg.setOnShowListener {
            dlg.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
        dlg.show()
    }

    private fun showCloudLoginLogoutDialog(serviceName: String, key: String, loginUrl: String) {
        val items = arrayOf("Login & Auto-Save Cookies ($serviceName)", "Logout / Clear Cookies ($serviceName)")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("$serviceName Account")
            .setItems(items) { _, which ->
                if (which == 0) {
                    if (key == "terabox") openTeraBoxLoginDialog()
                    else openCloudWebLogin(serviceName, key, loginUrl)
                } else {
                    if (key == "terabox") prefs.edit().remove("user_tb_ndus").apply()
                    CloudBrowser.clearServiceCookies(applicationContext, key)
                    toast("$serviceName logged out"); refreshCloudBadges()
                }
            }.show()
    }
}
