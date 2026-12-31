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
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope

class MainActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var imageView: ImageView
    private lateinit var tvPlaceholder: TextView
    private lateinit var etDriveLink: EditText
    private lateinit var btnDriveLogin: Button
    private lateinit var googleSignInClient: GoogleSignInClient

    private val DRIVE_READONLY_SCOPE = "https://www.googleapis.com/auth/drive.readonly"

    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            handleSelectedUri(uri)
        } else {
            Toast.makeText(this, "कोई फाइल नहीं चुनी गई", Toast.LENGTH_SHORT).show()
        }
    }

    private val signInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            updateDriveButton(account)
            Toast.makeText(this, "Drive Login सफल: ${account?.email}", Toast.LENGTH_SHORT).show()
        } catch (e: ApiException) {
            Toast.makeText(this, "Login फेल (Code: ${e.statusCode})", Toast.LENGTH_LONG).show()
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
        btnDriveLogin = findViewById(R.id.btnDriveLogin)

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DRIVE_READONLY_SCOPE))
            .build()
        googleSignInClient = GoogleSignIn.getClient(this, gso)

        updateDriveButton(GoogleSignIn.getLastSignedInAccount(this))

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
            val existing = GoogleSignIn.getLastSignedInAccount(this)
            if (existing != null) {
                Toast.makeText(this, "आप पहले से लॉगिन हैं: ${existing.email}", Toast.LENGTH_SHORT).show()
            } else {
                signInLauncher.launch(googleSignInClient.signInIntent)
            }
        }
    }

    private fun updateDriveButton(account: GoogleSignInAccount?) {
        btnDriveLogin.text = if (account != null) "Drive: OK" else "Drive Login"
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
        player?.setMediaItem(MediaItem.fromUri(uri))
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
        val match = Regex("/d/([a-zA-Z0-9_-]+)").find(url)
        return if (match != null) {
            "https://drive.google.com/uc?export=download&id=${match.groupValues[1]}"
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
