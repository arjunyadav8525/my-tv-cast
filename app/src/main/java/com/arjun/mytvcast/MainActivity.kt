package com.arjun.mytvcast

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class MainActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var imageView: ImageView
    private lateinit var tvPlaceholder: TextView
    private lateinit var etDriveLink: EditText

    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            handleSelectedUri(uri)
        } else {
            Toast.makeText(this, "कोई फाइल नहीं चुनी गई", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.playerView)
        imageView = findViewById(R.id.imageView)
        tvPlaceholder = findViewById(R.id.tvPlaceholder)
        etDriveLink = findViewById(R.id.etDriveLink)

        val btnConnectTv: Button = findViewById(R.id.btnConnectTv)
        val btnPickMedia: Button = findViewById(R.id.btnPickMedia)
        val btnPlayLink: Button = findViewById(R.id.btnPlayLink)
        val btnDriveLogin: Button = findViewById(R.id.btnDriveLogin)

        btnConnectTv.setOnClickListener {
            openCastSettings()
        }

        btnPickMedia.setOnClickListener {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        }

        btnPlayLink.setOnClickListener {
            val rawUrl = etDriveLink.text.toString().trim()
            if (rawUrl.isEmpty()) {
                Toast.makeText(this, "कृपया कोई लिंक डालें", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val directUrl = convertGoogleDriveUrl(rawUrl)
            playVideo(Uri.parse(directUrl))
        }

        btnDriveLogin.setOnClickListener {
            Toast.makeText(this, "Gmail Google Drive लॉगिन अगले अपडेट में जुड़ेगा", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleSelectedUri(uri: Uri) {
        val mimeType = contentResolver.getType(uri) ?: ""
        if (mimeType.startsWith("image/")) {
            stopVideo()
            tvPlaceholder.visibility = View.GONE
            playerView.visibility = View.GONE
            imageView.visibility = View.VISIBLE
            imageView.setImageURI(uri)
        } else {
            playVideo(uri)
        }
    }

    private fun playVideo(uri: Uri) {
        tvPlaceholder.visibility = View.GONE
        imageView.visibility = View.GONE
        playerView.visibility = View.VISIBLE

        if (player == null) {
            player = ExoPlayer.Builder(this).build()
            playerView.player = player
        }
        val mediaItem = MediaItem.fromUri(uri)
        player?.setMediaItem(mediaItem)
        player?.prepare()
        player?.playWhenReady = true
    }

    private fun stopVideo() {
        player?.stop()
    }

    private fun openCastSettings() {
        try {
            startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
        } catch (e: Exception) {
            Toast.makeText(this, "फोन की Cast / Screencast सेटिंग खोलें", Toast.LENGTH_SHORT).show()
        }
    }

    private fun convertGoogleDriveUrl(url: String): String {
        val regex = Regex("/d/([a-zA-Z0-9_-]+)")
        val match = regex.find(url)
        return if (match != null) {
            val fileId = match.groupValues[1]
            "https://drive.google.com/uc?export=download&id=$fileId"
        } else {
            url
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }
}
