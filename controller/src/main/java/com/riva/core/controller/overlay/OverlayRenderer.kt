package com.riva.core.controller.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Custom View + WindowManager drawing logic (from OverlayManager).
 * Draws colored numbered boxes over detected UI elements.
 */
internal class OverlayRenderer(private val context: Context) {

    companion object {
        private const val TAG = "OverlayRenderer"
        private val COLOR_SCHEME = arrayOf(
            Color.rgb(0, 122, 255),
            Color.rgb(255, 45, 85),
            Color.rgb(52, 199, 89),
            Color.rgb(255, 149, 0),
            Color.rgb(175, 82, 222),
            Color.rgb(255, 204, 0),
            Color.rgb(90, 200, 250),
            Color.rgb(88, 86, 214),
        )
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var overlayView: OverlayView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val elementRects = CopyOnWriteArrayList<ElementInfo>()
    private var isOverlayVisible = false
    @Volatile
    private var drawingEnabled = true
    private var positionOffsetY = 0

    data class ElementInfo(
        val rect: Rect,
        val type: String,
        val text: String,
        val color: Int,
        val index: Int,
    )

    fun show() {
        if (overlayView != null) {
            try {
                overlayView?.parent ?: run {
                    overlayView = null
                    createAndAddOverlay()
                    return
                }
            } catch (e: Exception) {
                overlayView = null
                createAndAddOverlay()
                return
            }
            return
        }
        createAndAddOverlay()
    }

    private fun createAndAddOverlay() {
        try {
            overlayView = OverlayView(context).apply {
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
            params.gravity = Gravity.TOP or Gravity.START

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }

            handler.post {
                try {
                    windowManager.addView(overlayView, params)
                    isOverlayVisible = true
                } catch (e: Exception) {
                    Log.e(TAG, "Error adding overlay: ${e.message}", e)
                    overlayView = null
                    isOverlayVisible = false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error creating overlay: ${e.message}", e)
            overlayView = null
            isOverlayVisible = false
        }
    }

    fun hide() {
        handler.post {
            try {
                overlayView?.let {
                    windowManager.removeView(it)
                    overlayView = null
                }
                isOverlayVisible = false
            } catch (e: Exception) {
                Log.e(TAG, "Error removing overlay: ${e.message}", e)
            }
        }
    }

    fun clearElements() {
        elementRects.clear()
    }

    fun addElement(left: Int, top: Int, right: Int, bottom: Int, type: String, text: String, index: Int) {
        val correctedRect = Rect(left, top + positionOffsetY, right, bottom + positionOffsetY)
        val color = COLOR_SCHEME[index % COLOR_SCHEME.size]
        elementRects.add(ElementInfo(correctedRect, type, text, color, index))
    }

    fun refresh() {
        handler.post {
            if (overlayView == null) {
                show()
            }
            overlayView?.invalidate()
        }
    }

    fun setOffsetY(offset: Int) {
        positionOffsetY = offset
    }

    fun setDrawingEnabled(enabled: Boolean) {
        drawingEnabled = enabled
        refresh()
    }

    fun isDrawingEnabled(): Boolean = drawingEnabled

    private inner class OverlayView(context: Context) : FrameLayout(context) {
        private val boxPaint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            isAntiAlias = true
            flags = Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG
        }

        private val textPaint = Paint().apply {
            color = Color.WHITE
            textSize = 32f
            isAntiAlias = true
            flags = Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG
        }

        private val textBackgroundPaint = Paint().apply {
            style = Paint.Style.FILL
            flags = Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG
        }

        init {
            setWillNotDraw(false)
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            try {
                if (!isOverlayVisible || !drawingEnabled) return
                super.onDraw(canvas)
                if (elementRects.isEmpty()) return

                for (elementInfo in elementRects) {
                    drawElement(canvas, elementInfo)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in onDraw: ${e.message}", e)
            }
        }

        private fun drawElement(canvas: Canvas, elementInfo: ElementInfo) {
            try {
                if (elementInfo.rect.width() <= 0 || elementInfo.rect.height() <= 0) return

                val colorWithAlpha = Color.argb(
                    255,
                    Color.red(elementInfo.color),
                    Color.green(elementInfo.color),
                    Color.blue(elementInfo.color),
                )

                boxPaint.color = colorWithAlpha

                textBackgroundPaint.color = Color.argb(
                    200,
                    Color.red(elementInfo.color),
                    Color.green(elementInfo.color),
                    Color.blue(elementInfo.color),
                )

                canvas.drawRect(elementInfo.rect, boxPaint)

                val displayText = "${elementInfo.index}"
                val textWidth = textPaint.measureText(displayText)
                val textHeight = 36f

                val textX = elementInfo.rect.right - textWidth - 4f
                val textY = elementInfo.rect.top + textHeight

                val backgroundPadding = 4f
                val backgroundRect = Rect(
                    (textX - backgroundPadding).toInt(),
                    (textY - textHeight).toInt(),
                    (textX + textWidth + backgroundPadding).toInt(),
                    (textY + backgroundPadding).toInt(),
                )

                canvas.drawRect(backgroundRect, textBackgroundPaint)
                canvas.drawText(displayText, textX, textY - backgroundPadding, textPaint)
            } catch (e: Exception) {
                Log.e(TAG, "Error drawing element ${elementInfo.index}: ${e.message}", e)
            }
        }
    }
}
