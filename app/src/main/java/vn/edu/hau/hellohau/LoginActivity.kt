package vn.edu.hau.hellohau

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import vn.edu.hau.hellohau.socket.ApiClient
import vn.edu.hau.hellohau.socket.SocketManager

class LoginActivity : AppCompatActivity() {

    private lateinit var dbHelper: ChatDBHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SocketManager.loadServerUrl(this)

        // Chưa đăng xuất thì vào thẳng Trang chủ, không cần mạng
        // (danh sách người dùng và tin nhắn lần trước đã được lưu trên máy)
        if (SocketManager.hasSession(this)) {
            val name = SocketManager.savedUsername(this).orEmpty()
            navigateToMain(ChatDBHelper(this).getOrCreateUserId(name), name)
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.login)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.Login)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        dbHelper = ChatDBHelper(this)

        val etUsername = findViewById<EditText>(R.id.etUsername)
        val etPassword = findViewById<EditText>(R.id.etPassword)
        val btnLogin = findViewById<Button>(R.id.btnLogin)
        val tvToRegister = findViewById<TextView>(R.id.tvToRegister)

        btnLogin.setOnClickListener {
            val username = etUsername.text.toString().trim()
            val password = etPassword.text.toString().trim()

            if (username.isEmpty() || password.isEmpty()) {
                Toast.makeText(this, "Vui lòng nhập đầy đủ thông tin", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // Tài khoản nằm trên server ở máy tính, không kiểm tra trong SQLite của máy nữa
            btnLogin.isEnabled = false
            ApiClient.login(username, password) { result ->
                btnLogin.isEnabled = true
                val name = result.username
                val token = result.token
                if (result.ok && name != null && token != null) {
                    SocketManager.saveSession(this, name, token)
                    val userId = dbHelper.getOrCreateUserId(name)
                    Toast.makeText(this, "Đăng nhập thành công!", Toast.LENGTH_SHORT).show()
                    navigateToMain(userId, name)
                } else {
                    Toast.makeText(this, result.error ?: "Đăng nhập thất bại", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // Nút góc trên bên trái: nhập địa chỉ server (IP máy tính chạy server)
        val tvServerAddress = findViewById<TextView>(R.id.tvServerAddress)
        showServerAddress(tvServerAddress)
        findViewById<ImageButton>(R.id.btnServerSettings).setOnClickListener {
            showServerDialog(tvServerAddress)
        }

        tvToRegister.setOnClickListener {
            val intent = Intent(this, RegisterActivity::class.java)
            startActivity(intent)
        }
    }

    private fun showServerAddress(label: TextView) {
        label.text = "Server: ${SocketManager.SERVER_URL.removePrefix("http://")}"
    }

    private fun showServerDialog(label: TextView) {
        val input = EditText(this).apply {
            setText(SocketManager.SERVER_URL.removePrefix("http://"))
            hint = "Ví dụ: 192.168.1.5:3000"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setSelection(text.length)
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }

        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Địa chỉ server")
            .setMessage("Nhập IP của máy tính đang chạy server (cổng mặc định 3000).")
            .setView(container)
            .setPositiveButton("Lưu", null)
            .setNegativeButton("Huỷ", null)
            .create()

        dialog.setOnShowListener {
            // Tự xử lý nút Lưu để giữ hộp thoại khi nhập sai
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = SocketManager.normalizeServerUrl(input.text.toString())
                if (url == null) {
                    input.error = "Địa chỉ không hợp lệ"
                    return@setOnClickListener
                }
                SocketManager.setServerUrl(this, url)
                showServerAddress(label)
                dialog.dismiss()

                // Thử kết nối luôn để biết địa chỉ có đúng không
                ApiClient.checkServer(url) { ok ->
                    val msg = if (ok) "Đã kết nối được server ${url.removePrefix("http://")}"
                    else "Đã lưu, nhưng chưa kết nối được ${url.removePrefix("http://")}. Kiểm tra server đã chạy và cùng mạng chưa."
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun navigateToMain(userId: Long, username: String) {
        val intent = Intent(this, HomeActivity::class.java).apply {
            putExtra("USER_ID", userId)
            putExtra("USERNAME", username)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
        finish()
    }
}
