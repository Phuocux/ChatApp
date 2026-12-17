package vn.edu.hau.hellohau

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import vn.edu.hau.hellohau.DataBase.ChatDBHelper
import vn.edu.hau.hellohau.media.FileDownloads
import vn.edu.hau.hellohau.media.FileOpener
import vn.edu.hau.hellohau.media.ImageViewerActivity
import vn.edu.hau.hellohau.media.VideoPlayerActivity
import vn.edu.hau.hellohau.socket.MediaLoader
import vn.edu.hau.hellohau.socket.SocketManager
import vn.edu.hau.hellohau.socket.SocketManager.MediaItem
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Bảng "File phương tiện và file" của một cuộc trò chuyện (bấm vào tên trên thanh trên cùng để mở).
 * - File phương tiện: ảnh, GIF, video, lưới 3 ô mỗi hàng, chia theo tháng, mới nhất trên cùng. Bấm để xem.
 * - File: các tệp khác (zip, rar, pdf...), có tên + đuôi, tải xuống máy, mở thư mục đã lưu, xoá khỏi máy.
 * Mỗi lần chỉ tải một trang từ server, cuộn gần cuối mới tải tiếp. Mất kết nối thì hiện những gì có trên máy.
 */
class ChatFilesSheet(
    private val activity: AppCompatActivity,
    private val target: String?,
    private val roomId: Long,
    private val myName: String,
    private val chatName: String,
    private val dbHelper: ChatDBHelper,
    private val onMembers: (() -> Unit)? = null
) {

    companion object {
        private const val MEDIA_PAGE = 30 // 10 hàng ảnh
        private const val FILE_PAGE = 20

        private const val TYPE_HEADER = 0
        private const val TYPE_MEDIA = 1
        private const val TYPE_FILE = 2
        private const val TYPE_LOADING = 3
    }

    private sealed class Row {
        data class Header(val label: String) : Row()
        data class Item(val item: MediaItem) : Row()
        object Loading : Row()
    }

    private val dialog = BottomSheetDialog(activity, R.style.RoundedBottomSheet)
    private val root: View = LayoutInflater.from(activity).inflate(R.layout.bottom_sheet_chat_files, null)
    private val rv: RecyclerView = root.findViewById(R.id.rvFiles)
    private val progress: View = root.findViewById(R.id.progressFiles)
    private val empty: View = root.findViewById(R.id.layoutFilesEmpty)
    private val offlineBanner: View = root.findViewById(R.id.tvFilesOffline)
    private val filterBar: View = root.findViewById(R.id.layoutMediaFilter)
    private val chips by lazy {
        mapOf(
            "media" to root.findViewById<TextView>(R.id.chipAll),
            "image" to root.findViewById(R.id.chipImage),
            "video" to root.findViewById(R.id.chipVideo)
        )
    }

    private var tab = 0 // 0 = file phương tiện, 1 = file
    private var mediaKind = "media"
    private val items = mutableListOf<MediaItem>()
    private val rows = mutableListOf<Row>()
    private var beforeId = 0L
    private var hasMore = true
    private var loading = false
    private var offline = false
    private var generation = 0 // đổi tab / bộ lọc thì bỏ kết quả của lần tải cũ

    // Tệp đã tải xuống (đọc một lần cho mỗi tệp, cập nhật khi tải / xoá)
    private val savedCache = HashMap<String, FileDownloads.Saved?>()

    private val adapter = FilesAdapter()
    private val timeFormat = SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.getDefault())
    private val dayFormat = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())

    fun show() {
        dialog.setContentView(root)
        root.findViewById<TextView>(R.id.tvFilesChatName).text = chatName
        root.findViewById<ImageButton>(R.id.btnFilesClose).setOnClickListener { dialog.dismiss() }
        root.findViewById<ImageButton>(R.id.btnFilesMembers).apply {
            visibility = if (onMembers != null) View.VISIBLE else View.GONE
            setOnClickListener {
                dialog.dismiss()
                onMembers?.invoke()
            }
        }

        val tabs = root.findViewById<TabLayout>(R.id.tabFiles)
        tabs.addTab(tabs.newTab().setText("File phương tiện"))
        tabs.addTab(tabs.newTab().setText("File"))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) {
                tab = t.position
                filterBar.visibility = if (tab == 0) View.VISIBLE else View.GONE
                load(reset = true)
            }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {
                rv.scrollToPosition(0)
            }
        })

        chips.forEach { (kind, chip) ->
            chip.isSelected = kind == mediaKind
            chip.setOnClickListener {
                if (mediaKind == kind) return@setOnClickListener
                mediaKind = kind
                chips.forEach { (k, c) -> c.isSelected = k == kind }
                load(reset = true)
            }
        }

        val grid = GridLayoutManager(activity, 3)
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (adapter.getItemViewType(position) == TYPE_MEDIA) 1 else 3
        }
        rv.layoutManager = grid
        rv.adapter = adapter
        rv.itemAnimator = null
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && grid.findLastVisibleItemPosition() >= adapter.itemCount - 7) load(reset = false)
            }
        })

        // Bảng cao gần hết màn hình, mở ra là kéo hết lên
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
                ?: return@setOnShowListener
            sheet.layoutParams.height = (activity.resources.displayMetrics.heightPixels * 0.9).toInt()
            sheet.requestLayout()
            BottomSheetBehavior.from(sheet).apply {
                skipCollapsed = true
                state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
        dialog.show()
        load(reset = true)
    }

    // ================= TẢI TỪNG TRANG =================

    private fun load(reset: Boolean) {
        if (reset) {
            generation++
            items.clear()
            beforeId = 0L
            hasMore = true
            loading = false
            offline = false
            rebuildRows()
        }
        if (loading || !hasMore) return
        loading = true
        val myGeneration = generation
        val kind = if (tab == 1) "file" else mediaKind
        val limit = if (tab == 1) FILE_PAGE else MEDIA_PAGE
        updateLoadingUi()

        SocketManager.listMedia(target, kind, beforeId, limit) { list, more ->
            if (myGeneration != generation) return@listMedia
            if (list != null) {
                onPage(list, more)
            } else {
                // Mất kết nối (hoặc server cũ chưa có tính năng này): lấy những gì đã có trên máy
                offline = true
                val types = when (kind) {
                    "file" -> arrayOf("file")
                    "image" -> arrayOf("image")
                    "video" -> arrayOf("video")
                    else -> arrayOf("image", "video")
                }
                val local = dbHelper.getMediaMessages(roomId, types, if (beforeId > 0) beforeId else Long.MAX_VALUE, limit)
                    .map { r ->
                        MediaItem(r[0].toLong(), r[1] ?: "", r[2] ?: "", r[3] ?: "",
                            r[4].toLongOrNull() ?: 0L, r[5].toLongOrNull() ?: 0L, r[6] ?: "")
                    }
                onPage(local, local.size == limit)
            }
        }
    }

    private fun onPage(list: List<MediaItem>, more: Boolean) {
        loading = false
        items.addAll(list)
        if (list.isNotEmpty()) beforeId = list.minOf { it.serverId }
        hasMore = more && list.isNotEmpty()
        rebuildRows()
        // Trang đầu chưa đủ đầy màn hình thì tải tiếp luôn
        rv.post {
            if (hasMore && !loading && !rv.canScrollVertically(1)) load(reset = false)
        }
    }

    private fun updateLoadingUi() {
        val firstPage = items.isEmpty()
        progress.visibility = if (loading && firstPage) View.VISIBLE else View.GONE
        offlineBanner.visibility = if (offline) View.VISIBLE else View.GONE
        if (offline) {
            (offlineBanner as TextView).text = if (SocketManager.isConnected())
                "Server chưa có tính năng này (cần khởi động lại server): chỉ hiện các file đã có trên máy"
            else "Đang mất kết nối server: chỉ hiện các file đã có trên máy"
        }
        val showEmpty = !loading && items.isEmpty()
        empty.visibility = if (showEmpty) View.VISIBLE else View.GONE
        if (showEmpty) {
            root.findViewById<ImageView>(R.id.ivFilesEmpty)
                .setImageResource(if (tab == 1) R.drawable.ic_file else R.drawable.ic_image)
            root.findViewById<TextView>(R.id.tvFilesEmpty).text = when {
                tab == 1 -> "Chưa có file nào trong đoạn chat"
                mediaKind == "image" -> "Chưa có ảnh nào trong đoạn chat"
                mediaKind == "video" -> "Chưa có video nào trong đoạn chat"
                else -> "Chưa có ảnh hoặc video nào trong đoạn chat"
            }
        }
        // Dòng "đang tải" ở cuối khi tải thêm trang sau
        val hasFooter = rows.lastOrNull() is Row.Loading
        val wantFooter = loading && !firstPage
        if (wantFooter && !hasFooter) {
            rows.add(Row.Loading)
            adapter.notifyItemInserted(rows.size - 1)
        } else if (!wantFooter && hasFooter) {
            rows.removeAt(rows.size - 1)
            adapter.notifyItemRemoved(rows.size)
        }
    }

    /** Dựng lại danh sách: tiêu đề tháng ("Tháng 12") rồi các mục của tháng đó. */
    private fun rebuildRows() {
        rows.clear()
        val now = Calendar.getInstance()
        var lastKey = -1
        val cal = Calendar.getInstance()
        for (item in items) {
            cal.timeInMillis = item.timestamp
            val year = cal.get(Calendar.YEAR)
            val month = cal.get(Calendar.MONTH) + 1
            val key = year * 12 + month
            if (key != lastKey) {
                lastKey = key
                rows.add(Row.Header(if (year == now.get(Calendar.YEAR)) "Tháng $month" else "Tháng $month, $year"))
            }
            rows.add(Row.Item(item))
        }
        adapter.notifyDataSetChanged()
        updateLoadingUi()
    }

    private fun senderLabel(item: MediaItem) = if (item.sender == myName) "Bạn" else item.sender

    // ================= XEM ẢNH / VIDEO =================

    private fun openMedia(item: MediaItem) {
        if (item.messageType == "video") {
            activity.startActivity(Intent(activity, VideoPlayerActivity::class.java).apply {
                putExtra(VideoPlayerActivity.EXTRA_REF, item.fileName)
                putExtra(VideoPlayerActivity.EXTRA_TITLE, senderLabel(item))
            })
        } else {
            activity.startActivity(Intent(activity, ImageViewerActivity::class.java).apply {
                putExtra(ImageViewerActivity.EXTRA_REF, item.fileName)
                putExtra(ImageViewerActivity.EXTRA_TITLE, senderLabel(item))
                putExtra(ImageViewerActivity.EXTRA_SUBTITLE, timeFormat.format(Date(item.timestamp)))
            })
        }
    }

    // ================= TỆP: TẢI XUỐNG / MỞ / XOÁ =================

    private fun savedOf(item: MediaItem): FileDownloads.Saved? =
        savedCache.getOrPut(item.fileName) { FileDownloads.saved(activity, item.fileName) }

    private fun refreshFile(fileName: String) {
        val pos = rows.indexOfFirst { it is Row.Item && it.item.fileName == fileName }
        if (pos >= 0) adapter.notifyItemChanged(pos)
    }

    private fun download(item: MediaItem) {
        if (FileDownloads.isDownloading(item.fileName)) return
        FileDownloads.download(activity, item.fileName, item.name,
            onProgress = { refreshFile(item.fileName) },
            done = { saved, error ->
                savedCache[item.fileName] = saved
                refreshFile(item.fileName)
                if (!dialog.isShowing) return@download
                if (saved != null) {
                    Toast.makeText(activity, "Đã tải xuống: ${saved.path}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(activity, error ?: "Không tải được tệp", Toast.LENGTH_LONG).show()
                }
            })
        refreshFile(item.fileName)
    }

    private fun showFileActions(item: MediaItem) {
        val saved = savedOf(item)
        if (FileDownloads.isDownloading(item.fileName)) {
            Toast.makeText(activity, "Đang tải xuống...", Toast.LENGTH_SHORT).show()
            return
        }
        val builder = MaterialAlertDialogBuilder(activity).setTitle(item.name)
        if (saved != null) {
            builder.setItems(arrayOf("Mở file", "Mở thư mục chứa file", "Xóa khỏi máy")) { _, which ->
                when (which) {
                    0 -> FileDownloads.openFile(activity, saved, item.name)
                    1 -> FileDownloads.openFolder(activity, saved)
                    2 -> confirmDelete(item, saved)
                }
            }
        } else {
            builder.setItems(arrayOf("Tải xuống máy", "Mở xem (không lưu vào máy)")) { _, which ->
                when (which) {
                    0 -> download(item)
                    1 -> FileOpener.open(activity, item.fileName, item.name)
                }
            }
        }
        builder.show()
    }

    private fun confirmDelete(item: MediaItem, saved: FileDownloads.Saved) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Xóa khỏi máy")
            .setMessage("Xóa \"${item.name}\" khỏi máy?\n\n${saved.path}\n\nFile vẫn còn trong đoạn chat, có thể tải lại sau.")
            .setPositiveButton("Xóa") { _, _ ->
                if (FileDownloads.delete(activity, item.fileName)) {
                    savedCache[item.fileName] = null
                    refreshFile(item.fileName)
                    Toast.makeText(activity, "Đã xóa khỏi máy", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(activity, "Không xóa được tệp", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    // ================= DANH SÁCH =================

    private inner class FilesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = when (val r = rows.getOrNull(position)) {
            is Row.Header -> TYPE_HEADER
            is Row.Item -> if (r.item.messageType == "file") TYPE_FILE else TYPE_MEDIA
            else -> TYPE_LOADING
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            val view = when (viewType) {
                TYPE_HEADER -> inflater.inflate(R.layout.item_files_header, parent, false)
                TYPE_MEDIA -> inflater.inflate(R.layout.item_media_cell, parent, false).apply {
                    // Ô vuông: cao bằng 1/3 chiều rộng danh sách
                    val width = parent.measuredWidth.takeIf { it > 0 } ?: parent.resources.displayMetrics.widthPixels
                    layoutParams.height = width / 3
                }
                TYPE_FILE -> inflater.inflate(R.layout.item_chat_file, parent, false)
                else -> inflater.inflate(R.layout.item_files_loading, parent, false)
            }
            return object : RecyclerView.ViewHolder(view) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView
            when (val r = rows[position]) {
                is Row.Header -> (v as TextView).text = r.label
                is Row.Item -> if (r.item.messageType == "file") bindFile(v, r.item) else bindMedia(v, r.item)
                Row.Loading -> {}
            }
        }

        private fun bindMedia(v: View, item: MediaItem) {
            val iv = v.findViewById<ImageView>(R.id.ivCell)
            val play = v.findViewById<View>(R.id.ivCellPlay)
            val badge = v.findViewById<TextView>(R.id.tvCellBadge)
            val isVideo = item.messageType == "video"
            val isGif = item.fileName.lowercase(Locale.ROOT).endsWith(".gif")
            if (isVideo) MediaLoader.loadVideoThumb(iv, item.fileName) else MediaLoader.load(iv, item.fileName)
            play.visibility = if (isVideo) View.VISIBLE else View.GONE
            badge.visibility = if (isGif) View.VISIBLE else View.GONE
            badge.text = "GIF"
            iv.contentDescription = (if (isVideo) "Video" else "Ảnh") + " của " + senderLabel(item)
            iv.setOnClickListener { openMedia(item) }
        }

        private fun bindFile(v: View, item: MediaItem) {
            val ext = item.name.substringAfterLast('.', "").uppercase(Locale.ROOT)
            v.findViewById<TextView>(R.id.tvFileExt).text = ext.take(4).ifEmpty { "FILE" }
            v.findViewById<TextView>(R.id.tvFileName).text = item.name.ifEmpty { item.fileName }
            v.findViewById<TextView>(R.id.tvFileInfo).text = listOf(
                FileOpener.formatSize(item.fileSize),
                if (ext.isNotEmpty()) "Tệp $ext" else "",
                senderLabel(item),
                if (item.timestamp > 0) dayFormat.format(Date(item.timestamp)) else ""
            ).filter { it.isNotEmpty() }.joinToString(" · ")

            val saved = savedOf(item)
            val downloading = FileDownloads.isDownloading(item.fileName)
            val tvSaved = v.findViewById<TextView>(R.id.tvFileSaved)
            tvSaved.visibility = if (saved != null) View.VISIBLE else View.GONE
            tvSaved.text = saved?.let { "✓ Đã lưu: ${it.path}" }

            val btn = v.findViewById<ImageButton>(R.id.btnFileAction)
            val ring = v.findViewById<ProgressBar>(R.id.progressFileDownload)
            val pct = v.findViewById<TextView>(R.id.tvFilePercent)
            btn.visibility = if (downloading) View.INVISIBLE else View.VISIBLE
            ring.visibility = if (downloading) View.VISIBLE else View.GONE
            pct.visibility = if (downloading) View.VISIBLE else View.GONE
            if (downloading) {
                val p = FileDownloads.progressOf(item.fileName)
                ring.progress = maxOf(p, 0)
                pct.text = if (p >= 0) "$p%" else "…"
            }
            if (saved != null) {
                btn.setImageResource(R.drawable.ic_folder)
                btn.contentDescription = "Mở thư mục chứa file"
                btn.setOnClickListener { FileDownloads.openFolder(activity, saved) }
            } else {
                btn.setImageResource(R.drawable.ic_download)
                btn.contentDescription = "Tải xuống"
                btn.setOnClickListener { download(item) }
            }
            // Bấm vào dòng: đã tải thì Mở file / Mở thư mục / Xóa khỏi máy, chưa tải thì Tải xuống / Mở xem
            v.setOnClickListener { showFileActions(item) }
            v.setOnLongClickListener {
                showFileActions(item)
                true
            }
        }
    }
}
