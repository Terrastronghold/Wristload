package com.elisalas.wristload

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.min

/**
 * The face editor's picture: drag to move, pinch to zoom. The watch face ([overlay]) is drawn on
 * top so what you see is exactly what goes on the watch.
 */
class CropView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var source: Bitmap? = null
        set(v) { field = v; invalidate() }
    var overlay: Bitmap? = null
        set(v) { field = v; invalidate() }
    var crop = CropState()
        set(v) { field = v; invalidate() }
    /** Called when the user finishes moving or zooming. */
    var onCropChanged: ((CropState) -> Unit)? = null

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = 0x33000000 }
    private val circle = Path()

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            crop = clamp(crop.copy(zoom = (crop.zoom * d.scaleFactor).coerceIn(1f, 6f)))
            return true
        }
    })
    private var lastX = 0f
    private var lastY = 0f

    override fun onMeasure(w: Int, h: Int) {
        val size = min(MeasureSpec.getSize(w), MeasureSpec.getSize(h).takeIf { it > 0 } ?: Int.MAX_VALUE)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(c: Canvas) {
        val s = width.toFloat()
        circle.reset(); circle.addCircle(s / 2, s / 2, s / 2, Path.Direction.CW)
        c.save(); c.clipPath(circle)
        c.drawColor(Color.BLACK)
        source?.let { src ->
            val r = FaceMaker.cropRect(src.width, src.height, crop)
            val m = Matrix().apply { setRectToRect(r, RectF(0f, 0f, s, s), Matrix.ScaleToFit.FILL) }
            c.drawBitmap(src, m, bmpPaint)
        }
        overlay?.let { c.drawBitmap(it, null, RectF(0f, 0f, s, s), bmpPaint) }
        c.restore()
        c.drawCircle(s / 2, s / 2, s / 2 - 1.5f, rim)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val src = source ?: return false
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastX = e.x; lastY = e.y; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = if (e.actionIndex == 0 && e.pointerCount > 1) 1 else 0
                lastX = e.getX(i); lastY = e.getY(i)
            }
            MotionEvent.ACTION_MOVE -> if (!scaler.isInProgress && e.pointerCount == 1) {
                // Dragging moves the picture under the circle (the crop center moves the other way)
                val r = FaceMaker.cropRect(src.width, src.height, crop)
                val pxPerView = r.width() / width
                crop = clamp(crop.copy(
                    cx = crop.cx - (e.x - lastX) * pxPerView / src.width,
                    cy = crop.cy - (e.y - lastY) * pxPerView / src.height,
                ))
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                onCropChanged?.invoke(crop)
            }
        }
        return true
    }

    /** Keeps the crop center where the square still fits inside the picture. */
    private fun clamp(c: CropState): CropState {
        val src = source ?: return c
        val r = FaceMaker.cropRect(src.width, src.height, c)
        return c.copy(cx = r.centerX() / src.width, cy = r.centerY() / src.height)
    }
}
