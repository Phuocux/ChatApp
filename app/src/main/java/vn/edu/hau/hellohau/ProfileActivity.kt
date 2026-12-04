package vn.edu.hau.hellohau

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.imageview.ShapeableImageView

class ProfileActivity : AppCompatActivity() {

    private var currentUserId: Long = -1L
    private var currentUsername: String = ""
    private lateinit var imgProfileAvatar: ShapeableImageView

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            imgProfileAvatar.setImageURI(it)
            saveAvatarUri(it.toString())
            Toast.makeText(this, "Đã cập nhật ảnh đại diện mới!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.profile)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.mainProfile)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        currentUserId = intent.getLongExtra("USER_ID", 1L)
        currentUsername = intent.getStringExtra("USERNAME") ?: "Nguyễn Văn A"

        imgProfileAvatar = findViewById(R.id.imgProfileAvatar)
        val tvProfileName = findViewById<TextView>(R.id.tvProfileName)
        val tvProfileUsername = findViewById<TextView>(R.id.tvProfileUsername)
        val btnEditProfile = findViewById<Button>(R.id.btnEditProfile)
        val btnLogout = findViewById<Button>(R.id.btnLogout)

        tvProfileName.text = currentUsername
        tvProfileUsername.text = currentUsername.lowercase().replace(" ", "")

        // Tải ảnh đại diện đã lưu (nếu có)
        loadSavedAvatar()

        // Click chọn ảnh từ thư viện thiết bị
        imgProfileAvatar.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        btnEditProfile.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        btnLogout.setOnClickListener {
            Toast.makeText(this, "Đã đăng xuất tài khoản", Toast.LENGTH_SHORT).show()
            val intent = Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
            finish()
        }

        // Bottom Navigation Listeners
        val btnNavChat = findViewById<ImageButton>(R.id.btnNavChat)
        val btnNavFriends = findViewById<ImageButton>(R.id.btnNavFriends)
        val btnNavHome = findViewById<ImageButton>(R.id.btnNavHome)

        btnNavChat.setOnClickListener {
            val intent = Intent(this, HomeActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
        }

        btnNavFriends.setOnClickListener {
            val intent = Intent(this, FriendsActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
        }

        btnNavHome.setOnClickListener {
            val intent = Intent(this, HomeActivity::class.java).apply {
                putExtra("USER_ID", currentUserId)
                putExtra("USERNAME", currentUsername)
            }
            startActivity(intent)
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
        }
    }

    private fun loadSavedAvatar() {
        val prefs = getSharedPreferences("USER_PREFS", MODE_PRIVATE)
        val uriStr = prefs.getString("AVATAR_URI_$currentUserId", null)
        if (!uriStr.isNullOrEmpty()) {
            try {
                imgProfileAvatar.setImageURI(Uri.parse(uriStr))
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun saveAvatarUri(uriStr: String) {
        val prefs = getSharedPreferences("USER_PREFS", MODE_PRIVATE)
        prefs.edit().putString("AVATAR_URI_$currentUserId", uriStr).apply()
    }
}
