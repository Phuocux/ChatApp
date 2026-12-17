package vn.edu.hau.hellohau.media

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/**
 * ImageView phóng to được: 2 ngón để zoom, kéo để di chuyển, chạm 2 lần để phóng to / thu nhỏ.
 * onSingleTap: chạm 1 lần (dùng để ẩn / hiện thanh công cụ).
 */
class ZoomImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {

    var onSingleTap: (() -> Unit)? = null

    private val drawMatrix = Matrix()
    private var baseScale = 1f   // tỉ lệ vừa khít màn hình
    private var zoom = 1f        // phóng thêm so với vừa khít
    private val maxZoom = 5f

    init {
        scaleType = ScaleType.MATRIX
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val newZoom = (zoom * detector.scaleFactor).coerceIn(1f, maxZoom)
            val factor = newZoom / zoom
            zoom = newZoom
            drawMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
            fixBounds()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom > 1f) {
                drawMatrix.postTranslate(-dx, -dy)
                fixBounds()
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1f) {
                fitToView()
            } else {
                zoom = 2.5f
                drawMatrix.postScale(2.5f, 2.5f, e.x, e.y)
                fixBounds()
            }
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onSingleTap?.invoke()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        // Đang phóng to thì không cho màn hình cha cuộn
        parent?.requestDisallowInterceptTouchEvent(zoom > 1f)
        return true
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        fitToView()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToView()
    }

    /** Ảnh vừa khít và nằm giữa màn hình. */
    fun fitToView() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        baseScale = minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
        zoom = 1f
        drawMatrix.reset()
        drawMatrix.postScale(baseScale, baseScale)
        drawMatrix.postTranslate(
            (width - d.intrinsicWidth * baseScale) / 2f,
            (height - d.intrinsicHeight * baseScale) / 2f
        )
        imageMatrix = drawMatrix
    }

    // Không để ảnh trôi ra ngoài: nhỏ hơn màn hình thì căn giữa, lớn hơn thì không hở mép
    private fun fixBounds() {
        val d = drawable ?: return
        val rect = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        drawMatrix.mapRect(rect)
        var dx = 0f
        var dy = 0f
        if (rect.width() <= width) dx = (width - rect.width()) / 2f - rect.left
        else if (rect.left > 0) dx = -rect.left
        else if (rect.right < width) dx = width - rect.right
        if (rect.height() <= height) dy = (height - rect.height()) / 2f - rect.top
        else if (rect.top > 0) dy = -rect.top
        else if (rect.bottom < height) dy = height - rect.bottom
        drawMatrix.postTranslate(dx, dy)
        imageMatrix = drawMatrix
    }
}
