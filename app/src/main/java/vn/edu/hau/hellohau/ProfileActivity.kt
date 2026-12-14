package vn.edu.hau.hellohau

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import java.io.ByteArrayOutputStream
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
import vn.edu.hau.hellohau.socket.ApiClient
import vn.edu.hau.hellohau.socket.AvatarLoader
import vn.edu.hau.hellohau.socket.SocketManager

class ProfileActivity : AppCompatActivity() {

    private var currentUserId: Long = -1L
    private var currentUsername: String = ""
    private lateinit var imgProfileAvatar: ShapeableImageView

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { uploadAvatar(it) }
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
            // Ngắt kết nối server và xoá phiên đăng nhập đã lưu
            SocketManager.logout(this)
            Toast.makeText(this, "Đã đăng xuất tài khoản", Toast.LENGTH_SHORT).show()
            val intent = Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
            finish()
        }

        BottomNav.setup(this, BottomNav.Tab.PROFILE)
    }

    override fun onResume() {
        super.onResume()
        BottomNav.updateBadge(this)
        SocketManager.setUsersListener { BottomNav.updateBadge(this) }
    }

    override fun onPause() {
        SocketManager.setUsersListener(null)
        super.onPause()
    }

    /** Ảnh đại diện của mình lấy từ server (đã lưu đệm trên máy). */
    private fun loadSavedAvatar() {
        AvatarLoader.load(imgProfileAvatar, currentUsername, SocketManager.myAvatarVersion)
    }

    /** Thu nhỏ ảnh vừa chọn rồi tải lên server để người khác cũng thấy. */
    private fun uploadAvatar(uri: Uri) {
        val jpeg = try {
            val original = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: throw IllegalArgumentException("Không đọc được ảnh")
            val scale = minOf(1f, 512f / maxOf(original.width, original.height))
            val bitmap = Bitmap.createScaledBitmap(
                original, (original.width * scale).toInt().coerceAtLeast(1),
                (original.height * scale).toInt().coerceAtLeast(1), true
            )
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                out.toByteArray()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Không đọc được ảnh đã chọn", Toast.LENGTH_SHORT).show()
            return
        }

        val token = SocketManager.savedToken(this) ?: return
        Toast.makeText(this, "Đang tải ảnh lên...", Toast.LENGTH_SHORT).show()
        ApiClient.uploadAvatar(token, jpeg) { result ->
            if (result.ok) {
                AvatarLoader.putLocal(cacheDir, currentUsername, result.avatarVersion, jpeg)
                SocketManager.setMyAvatarVersion(result.avatarVersion)
                loadSavedAvatar()
                Toast.makeText(this, "Đã cập nhật ảnh đại diện mới!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, result.error ?: "Không tải ảnh lên được", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
