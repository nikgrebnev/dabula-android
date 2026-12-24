package org.dabula.vpn.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Viewfinder frame overlay showing the centered target QR scan region matching the decoder crop.
 */
class QrReticleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val cornerRadius = 16f * density
    private val bracketLength = 26f * density

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(112, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(96, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
    }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val scrimPath = Path().apply {
        fillType = Path.FillType.EVEN_ODD
    }
    private val bracketPath = Path()
    private val frameRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val maxHeightBound = h * 0.62f
        val side = min(min(w, h) * 0.72f, maxHeightBound).coerceAtLeast(120f * density)
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        frameRect.set(left, top, left + side, top + side)

        scrimPath.reset()
        scrimPath.addRect(0f, 0f, w, h, Path.Direction.CW)
        scrimPath.addRoundRect(frameRect, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.drawPath(scrimPath, scrimPaint)

        canvas.drawRoundRect(frameRect, cornerRadius, cornerRadius, borderPaint)

        val r = frameRect.right
        val b = frameRect.bottom
        val arm = min(bracketLength, side * 0.2f)
        val cr = min(cornerRadius, arm * 0.6f)

        bracketPath.reset()
        // Top-left
        bracketPath.moveTo(left, top + arm)
        bracketPath.lineTo(left, top + cr)
        bracketPath.quadTo(left, top, left + cr, top)
        bracketPath.lineTo(left + arm, top)
        // Top-right
        bracketPath.moveTo(r - arm, top)
        bracketPath.lineTo(r - cr, top)
        bracketPath.quadTo(r, top, r, top + cr)
        bracketPath.lineTo(r, top + arm)
        // Bottom-right
        bracketPath.moveTo(r, b - arm)
        bracketPath.lineTo(r, b - cr)
        bracketPath.quadTo(r, b, r - cr, b)
        bracketPath.lineTo(r - arm, b)
        // Bottom-left
        bracketPath.moveTo(left + arm, b)
        bracketPath.lineTo(left + cr, b)
        bracketPath.quadTo(left, b, left, b - cr)
        bracketPath.lineTo(left, b - arm)

        canvas.drawPath(bracketPath, bracketPaint)
    }
}
