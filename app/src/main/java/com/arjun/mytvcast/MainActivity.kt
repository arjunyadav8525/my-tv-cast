package com.arjun.mytvcast

import android.app.AlertDialog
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

data class DriveItem(
    val id: String,
    val name: String,
    val mimeType: String
) {
    val isFolder: Boolean
        get() = mimeType == "application/vnd.google-apps.folder"
}

class MainActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var imageView: ImageView
    private lateinit var tvPlaceholder: TextView
    private lateinit var etDriveLink: EditText
    private lateinit var btnDriveLogin: Button
    private lateinit var googleSignInClient: GoogleSignInClient

    private val DRIVE_READONLY_SCOPE = "https://www.googleapis.com/auth/drive.readonly"
    private val folderStack = mutableListOf<Pair<String, String>>()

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
            if (account != null) {
                openDriveBrowser("root", "My Drive")
            }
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
                Toast.makeText(this, "कृपया Google Drive या TeraBox लिंक डालें", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (isTeraBoxUrl(rawUrl)) {
                showCastReadyState("TeraBox लिंक", rawUrl, isTeraBox = true)
            } else {
                val directUrl = convertGoogleDriveUrl(rawUrl)
                showCastReadyState("Google Drive / Direct लिंक", directUrl, isTeraBox = false)
            }
        }

        btnDriveLogin.setOnClickListener {
            val existing = GoogleSignIn.getLastSignedInAccount(this)
            if (existing != null) {
                folderStack.clear()
                openDriveBrowser("root", "My Drive")
            } else {
                signInLauncher.launch(googleSignInClient.signInIntent)
            }
        }
    }

    private fun updateDriveButton(account: GoogleSignInAccount?) {
        btnDriveLogin.text = if (account != null) "Drive Files" else "Drive Login"
    }

    private fun openDriveBrowser(folderId: String, folderName: String) {
        val account = GoogleSignIn.getLastSignedInAccount(this)?.account
        if (account == null) {
            Toast.makeText(this, "पहले Drive Login करें", Toast.LENGTH_SHORT).show()
            return
        }

        Toast.makeText(this, "$folderName लोड हो रहा है...", Toast.LENGTH_SHORT).show()

        thread {
            try {
                val token = GoogleAuthUtil.getToken(
                    this,
                    account,
                    "oauth2:$DRIVE_READONLY_SCOPE"
                )

                val query = "'$folderId' in parents and trashed = false and " +
                        "(mimeType = 'application/vnd.google-apps.folder' or mimeType contains 'video/' or mimeType contains 'image/')"
                val encodedQ = URLEncoder.encode(query, "UTF-8")
                val urlStr = "https://www.googleapis.com/drive/v3/files?q=$encodedQ" +
                        "&fields=files(id,name,mimeType)&orderBy=folder,name&pageSize=100"

                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $token")
                    connectTimeout = 10000
                    readTimeout = 10000
                }

                val responseCode = conn.responseCode
                val body = if (responseCode in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "Error $responseCode"
                }
                conn.disconnect()

                if (responseCode !in 200..299) {
                    runOnUiThread {
                        Toast.makeText(this, "Drive Error ($responseCode)", Toast.LENGTH_LONG).show()
                    }
                    return@thread
                }

                val json = JSONObject(body)
                val filesArr = json.optJSONArray("files")
                val items = mutableListOf<DriveItem>()
                if (filesArr != null) {
                    for (i in 0 until filesArr.length()) {
                        val obj = filesArr.getJSONObject(i)
                        items.add(
                            DriveItem(
                                id = obj.getString("id"),
                                name = obj.getString("name"),
                                mimeType = obj.optString("mimeType", "")
                            )
                        )
                    }
                }

                runOnUiThread {
                    showDriveFolderDialog(folderId, folderName, items)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "फाइल लोड करने में समस्या: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showDriveFolderDialog(folderId: String, folderName: String, items: List<DriveItem>) {
        val labels = items.map {
            when {
                it.isFolder -> "📁 ${it.name}"
                it.mimeType.startsWith("video/") -> "🎬 ${it.name}"
                else -> "🖼️ ${it.name}"
            }
        }.toTypedArray()

        val builder = AlertDialog.Builder(this)
            .setTitle("Google Drive: $folderName")

        if (items.isEmpty()) {
            builder.setMessage("इस फोल्डर में कोई वीडियो, फोटो या सब-फोल्डर नहीं मिला।")
        } else {
            builder.setItems(labels) { _, which ->
                val selected = items[which]
                if (selected.isFolder) {
                    folderStack.add(Pair(folderId, folderName))
                    openDriveBrowser(selected.id, selected.name)
                } else {
                    val shareLink = "https://drive.google.com/file/d/${selected.id}/view"
                    val directUrl = "https://drive.google.com/uc?export=download&id=${selected.id}"
                    etDriveLink.setText(shareLink)
                    showCastReadyState(selected.name, directUrl, isTeraBox = false)
                }
            }
        }

        if (folderStack.isNotEmpty()) {
            builder.setNegativeButton("⬅ वापस") { _, _ ->
                val prev = folderStack.removeAt(folderStack.size - 1)
                openDriveBrowser(prev.first, prev.second)
            }
        } else {
            builder.setNegativeButton("बंद करें", null)
        }

        builder.show()
    }

    private fun showCastReadyState(title: String, url: String, isTeraBox: Boolean) {
        stopVideo()
        playerView.visibility = View.GONE
        imageView.visibility = View.GONE
        tvPlaceholder.visibility = View.VISIBLE

        val sourceNote = if (isTeraBox) {
            "🔗 TeraBox लिंक पहचाना गया है।\nइसे सीधे टीवी पर चलाने के लिए अगले अपडेट में DLNA स्ट्रीम पार्सर जोड़ा जाएगा।"
        } else {
            "ऊपर 'Connect TV' से Samsung TV चुनकर कास्ट करें।"
        }

        tvPlaceholder.text = "📺 TV पर कास्ट के लिए तैयार:\n$title\n\n(फोन की स्क्रीन और आवाज़ बंद रखी गई है)\n$sourceNote"
        Toast.makeText(this, "चुन लिया गया: $title", Toast.LENGTH_SHORT).show()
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
            showCastReadyState("फोन वीडियो", uri.toString(), isTeraBox = false)
        }
    }

    private fun stopVideo() {
        player?.stop()
    }

    private fun openCastSettings() {
        try {
            startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
        } catch (e: Exception) {
            Toast.makeText(this, "फोन की Cast / Smart View सेटिंग खोलें", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isTeraBoxUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("terabox") || lower.contains("1024tera") || lower.contains("terasharelink")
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
