package vn.edu.hau.hellohau.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import vn.edu.hau.hellohau.socket.MediaLoader
import java.io.File
import java.util.Locale

/** Mở tệp tài liệu (pdf, docx, xlsx, zip...) bằng app có sẵn trên máy. */
object FileOpener {

    /** Tải tệp về (nếu chưa có) rồi mở. displayName: tên file gốc, để app khác nhận đúng loại và tên. */
    fun open(context: Context, ref: String, displayName: String) {
        Toast.makeText(context, "Đang mở $displayName...", Toast.LENGTH_SHORT).show()
        MediaLoader.fetch(context, ref) { file ->
            if (file == null) {
                Toast.makeText(context, "Không tải được tệp", Toast.LENGTH_SHORT).show()
                return@fetch
            }
            // Chép ra tên gốc để app mở tệp hiện đúng tên
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { file.name }
            val named = File(dir, safeName)
            try {
                if (!named.exists() || named.length() != file.length()) file.copyTo(named, overwrite = true)
            } catch (e: Exception) {
                Toast.makeText(context, "Không mở được tệp", Toast.LENGTH_SHORT).show()
                return@fetch
            }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", named)
            val ext = named.extension.lowercase(Locale.ROOT)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                context.startActivity(Intent.createChooser(intent, "Mở bằng"))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(context, "Máy chưa có app mở được tệp .$ext", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** "1,5 MB", "820 KB". */
    fun formatSize(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format(Locale.forLanguageTag("vi"), "%.1f MB", bytes / 1024.0 / 1024.0)
    }
}
