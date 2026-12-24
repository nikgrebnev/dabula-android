package org.dabula.vpn.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import org.dabula.vpn.R
import org.dabula.vpn.model.LiveSpeedPoint
import org.dabula.vpn.model.TrafficFormatter
import org.dabula.vpn.model.VolumeBucket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min

class TrafficChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode {
        SPEED_LINE,
        VOLUME_BAR
    }

    var mode: Mode = Mode.SPEED_LINE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var speedPoints: List<LiveSpeedPoint> = emptyList()
    private var volumeBuckets: List<VolumeBucket> = emptyList()
    private var dailyBuckets: Boolean = false
    private var emptyText: String = "No traffic yet"

    private val density = resources.displayMetrics.density

    private var rxColor: Int = Color.BLUE
    private var txColor: Int = Color.rgb(217, 119, 6)
    private var gridColor: Int = Color.GRAY
    private var axisTextColor: Int = Color.GRAY
    private var emptyTextColor: Int = Color.GRAY

    private var cachedGradTop = Float.NaN
    private var cachedGradBottom = Float.NaN
    private var cachedRxColor = 0
    private var cachedTxColor = 0

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    private val axisTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
    }

    private val emptyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(13f)
        textAlign = Paint.Align.CENTER
    }

    private val rxLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val txLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val rxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val txFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val rxBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val txBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val rxLinePath = Path()
    private val txLinePath = Path()
    private val rxFillPath = Path()
    private val txFillPath = Path()
    private val barPath = Path()
    private val barRect = RectF()

    private val timeFormatHm = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val timeFormatHms = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val dateFormatUtc = SimpleDateFormat("MMM d", Locale.getDefault()).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    private val reusableDate = Date()

    init {
        refreshThemeColors()
    }

    fun setSpeedPoints(points: List<LiveSpeedPoint>) {
        speedPoints = points
        invalidate()
    }

    fun setVolumeBuckets(buckets: List<VolumeBucket>, daily: Boolean = false) {
        volumeBuckets = buckets
        dailyBuckets = daily
        invalidate()
    }

    fun setEmptyText(text: String) {
        emptyText = text
        invalidate()
    }

    fun setEmptyLabel(text: String) {
        setEmptyText(text)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshThemeColors()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshThemeColors()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = dp(280f).toInt() + paddingLeft + paddingRight
        val desiredHeight = dp(176f).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec)
        )
    }

    private fun refreshThemeColors() {
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val themePrimary = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorPrimary,
            ContextCompat.getColor(context, R.color.dabula_primary)
        )
        rxColor = if (isNight && ColorUtils.calculateLuminance(themePrimary) < 0.25) {
            Color.rgb(96, 165, 250)
        } else {
            themePrimary
        }

        txColor = if (isNight) {
            Color.rgb(251, 191, 36)
        } else {
            Color.rgb(217, 119, 6)
        }

        val onSurface = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurface,
            ContextCompat.getColor(context, R.color.dabula_on_surface)
        )
        val onSurfaceVariant = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            ContextCompat.getColor(context, R.color.dabula_on_surface_variant)
        )

        gridColor = ColorUtils.setAlphaComponent(onSurfaceVariant, 46)
        axisTextColor = ColorUtils.setAlphaComponent(onSurfaceVariant, 210)
        emptyTextColor = ColorUtils.setAlphaComponent(onSurface, 145)

        gridPaint.color = gridColor
        axisTextPaint.color = axisTextColor
        emptyTextPaint.color = emptyTextColor
        rxLinePaint.color = rxColor
        txLinePaint.color = txColor
        rxBarPaint.color = rxColor
        txBarPaint.color = txColor
    }

    private fun ensureGradients(chartTop: Float, chartBottom: Float) {
        if (cachedGradTop == chartTop &&
            cachedGradBottom == chartBottom &&
            cachedRxColor == rxColor &&
            cachedTxColor == txColor
        ) {
            return
        }
        cachedGradTop = chartTop
        cachedGradBottom = chartBottom
        cachedRxColor = rxColor
        cachedTxColor = txColor

        rxFillPaint.shader = LinearGradient(
            0f,
            chartTop,
            0f,
            chartBottom,
            ColorUtils.setAlphaComponent(rxColor, 72),
            ColorUtils.setAlphaComponent(rxColor, 6),
            Shader.TileMode.CLAMP
        )
        txFillPaint.shader = LinearGradient(
            0f,
            chartTop,
            0f,
            chartBottom,
            ColorUtils.setAlphaComponent(txColor, 44),
            ColorUtils.setAlphaComponent(txColor, 0),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val contentLeft = paddingLeft.toFloat() + dp(4f)
        val contentRight = (width - paddingRight).toFloat() - dp(4f)
        val contentTop = paddingTop.toFloat() + dp(10f)
        val contentBottom = (height - paddingBottom).toFloat() - dp(20f)

        if (contentRight <= contentLeft + dp(40f) || contentBottom <= contentTop + dp(24f)) {
            return
        }

        when (mode) {
            Mode.SPEED_LINE -> drawSpeedChart(canvas, contentLeft, contentTop, contentRight, contentBottom)
            Mode.VOLUME_BAR -> drawVolumeChart(canvas, contentLeft, contentTop, contentRight, contentBottom)
        }
    }

    private fun drawSpeedChart(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) {
        val hasTraffic = speedPoints.any { it.rxBps > 0L || it.txBps > 0L }
        if (!hasTraffic) {
            drawEmptyState(canvas, left, top, right, bottom)
            return
        }

        var rawMax = 0L
        for (p in speedPoints) {
            if (p.rxBps > rawMax) rawMax = p.rxBps
            if (p.txBps > rawMax) rawMax = p.txBps
        }
        val maxScale = niceCeil(max(rawMax, 1000L), 1000L)

        val topLabel = TrafficFormatter.formatBps(maxScale)
        val midLabel = TrafficFormatter.formatBps(maxScale / 2L)
        val zeroLabel = TrafficFormatter.formatBps(0L)

        val labelWidth = max(
            axisTextPaint.measureText(topLabel),
            max(axisTextPaint.measureText(midLabel), axisTextPaint.measureText(zeroLabel))
        )
        val chartRight = (right - labelWidth - dp(8f)).coerceAtLeast(left + dp(24f))
        val chartWidth = chartRight - left
        val chartHeight = bottom - top

        drawHorizontalGrid(
            canvas = canvas,
            chartLeft = left,
            chartRight = chartRight,
            rightEdge = right,
            chartTop = top,
            chartBottom = bottom,
            topLabel = topLabel,
            midLabel = midLabel,
            zeroLabel = zeroLabel
        )

        ensureGradients(top, bottom)

        rxLinePath.reset()
        txLinePath.reset()
        rxFillPath.reset()
        txFillPath.reset()

        val count = speedPoints.size
        if (count == 1) {
            val p = speedPoints[0]
            val yRx = bottom - (p.rxBps.toFloat() / maxScale) * chartHeight
            val yTx = bottom - (p.txBps.toFloat() / maxScale) * chartHeight
            rxLinePath.moveTo(left, yRx)
            rxLinePath.lineTo(chartRight, yRx)
            txLinePath.moveTo(left, yTx)
            txLinePath.lineTo(chartRight, yTx)

            rxFillPath.moveTo(left, yRx)
            rxFillPath.lineTo(chartRight, yRx)
            rxFillPath.lineTo(chartRight, bottom)
            rxFillPath.lineTo(left, bottom)
            rxFillPath.close()

            txFillPath.moveTo(left, yTx)
            txFillPath.lineTo(chartRight, yTx)
            txFillPath.lineTo(chartRight, bottom)
            txFillPath.lineTo(left, bottom)
            txFillPath.close()
        } else {
            val stepX = chartWidth / (count - 1).toFloat()
            var prevX = left
            var prevYRx = bottom - (speedPoints[0].rxBps.toFloat() / maxScale) * chartHeight
            var prevYTx = bottom - (speedPoints[0].txBps.toFloat() / maxScale) * chartHeight

            rxLinePath.moveTo(prevX, prevYRx)
            rxFillPath.moveTo(prevX, prevYRx)
            txLinePath.moveTo(prevX, prevYTx)
            txFillPath.moveTo(prevX, prevYTx)

            for (i in 1 until count) {
                val x = left + i * stepX
                val yRx = bottom - (speedPoints[i].rxBps.toFloat() / maxScale) * chartHeight
                val yTx = bottom - (speedPoints[i].txBps.toFloat() / maxScale) * chartHeight
                val midX = (prevX + x) * 0.5f

                rxLinePath.cubicTo(midX, prevYRx, midX, yRx, x, yRx)
                rxFillPath.cubicTo(midX, prevYRx, midX, yRx, x, yRx)

                txLinePath.cubicTo(midX, prevYTx, midX, yTx, x, yTx)
                txFillPath.cubicTo(midX, prevYTx, midX, yTx, x, yTx)

                prevX = x
                prevYRx = yRx
                prevYTx = yTx
            }

            rxFillPath.lineTo(prevX, bottom)
            rxFillPath.lineTo(left, bottom)
            rxFillPath.close()

            txFillPath.lineTo(prevX, bottom)
            txFillPath.lineTo(left, bottom)
            txFillPath.close()
        }

        canvas.drawPath(rxFillPath, rxFillPaint)
        canvas.drawPath(txFillPath, txFillPaint)
        canvas.drawPath(txLinePath, txLinePaint)
        canvas.drawPath(rxLinePath, rxLinePaint)

        val firstTs = speedPoints.first().tsSec
        val midTs = speedPoints[count / 2].tsSec
        val lastTs = speedPoints.last().tsSec
        val spanSec = (lastTs - firstTs).coerceAtLeast(0L)
        val formatter = if (spanSec in 1L..900L) timeFormatHms else timeFormatHm

        drawXAxisLabels(
            canvas = canvas,
            chartLeft = left,
            chartRight = chartRight,
            baselineY = bottom + dp(14f),
            startLabel = formatTimestamp(formatter, firstTs),
            midLabel = if (count >= 3) formatTimestamp(formatter, midTs) else null,
            endLabel = if (count >= 2) formatTimestamp(formatter, lastTs) else null
        )
    }

    private fun drawVolumeChart(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) {
        val hasTraffic = volumeBuckets.any { it.rxBytes > 0L || it.txBytes > 0L }
        if (!hasTraffic) {
            drawEmptyState(canvas, left, top, right, bottom)
            return
        }

        var rawMax = 0L
        for (b in volumeBuckets) {
            val total = b.totalBytes
            if (total > rawMax) rawMax = total
        }
        val maxScale = niceCeil(max(rawMax, 1024L), 1024L)

        val topLabel = TrafficFormatter.formatBytes(maxScale)
        val midLabel = TrafficFormatter.formatBytes(maxScale / 2L)
        val zeroLabel = TrafficFormatter.formatBytes(0L)

        val labelWidth = max(
            axisTextPaint.measureText(topLabel),
            max(axisTextPaint.measureText(midLabel), axisTextPaint.measureText(zeroLabel))
        )
        val chartRight = (right - labelWidth - dp(8f)).coerceAtLeast(left + dp(24f))
        val chartWidth = chartRight - left
        val chartHeight = bottom - top

        drawHorizontalGrid(
            canvas = canvas,
            chartLeft = left,
            chartRight = chartRight,
            rightEdge = right,
            chartTop = top,
            chartBottom = bottom,
            topLabel = topLabel,
            midLabel = midLabel,
            zeroLabel = zeroLabel
        )

        val count = volumeBuckets.size
        val slotWidth = chartWidth / count.toFloat()
        val barWidth = (slotWidth * 0.62f).coerceIn(dp(3f), dp(22f))
        val cornerRadius = min(dp(3f), barWidth * 0.5f)
        val minBarHeight = dp(2f)

        for (i in 0 until count) {
            val bucket = volumeBuckets[i]
            val total = bucket.totalBytes
            if (total <= 0L) continue

            val slotCenterX = left + (i + 0.5f) * slotWidth
            val barLeft = slotCenterX - barWidth * 0.5f
            val barRight = slotCenterX + barWidth * 0.5f

            val totalHeight = max(
                (total.toFloat() / maxScale) * chartHeight,
                minBarHeight
            ).coerceAtMost(chartHeight)

            val rxFraction = bucket.rxBytes.toFloat() / total.toFloat()
            val rxHeight = totalHeight * rxFraction
            val txHeight = totalHeight - rxHeight
            val barTop = bottom - totalHeight

            if (bucket.rxBytes > 0L && bucket.txBytes > 0L) {
                val splitY = bottom - rxHeight
                barRect.set(barLeft, splitY, barRight, bottom)
                canvas.drawRect(barRect, rxBarPaint)

                drawTopRoundedRect(canvas, barLeft, barTop, barRight, splitY, cornerRadius, txBarPaint)
            } else if (bucket.rxBytes > 0L) {
                drawTopRoundedRect(canvas, barLeft, barTop, barRight, bottom, cornerRadius, rxBarPaint)
            } else {
                drawTopRoundedRect(canvas, barLeft, barTop, barRight, bottom, cornerRadius, txBarPaint)
            }
        }

        val formatter = if (dailyBuckets) dateFormatUtc else timeFormatHm
        val firstTs = volumeBuckets.first().bucketStartSec
        val midTs = volumeBuckets[count / 2].bucketStartSec
        val lastTs = volumeBuckets.last().bucketStartSec

        drawXAxisLabels(
            canvas = canvas,
            chartLeft = left,
            chartRight = chartRight,
            baselineY = bottom + dp(14f),
            startLabel = formatTimestamp(formatter, firstTs),
            midLabel = if (count >= 3) formatTimestamp(formatter, midTs) else null,
            endLabel = if (count >= 2) formatTimestamp(formatter, lastTs) else null
        )
    }

    private fun drawTopRoundedRect(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        paint: Paint
    ) {
        if (bottom <= top) return
        val r = min(radius, (bottom - top) * 0.5f)
        barPath.reset()
        barRect.set(left, top, right, bottom)
        barPath.addRoundRect(
            barRect,
            floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f),
            Path.Direction.CW
        )
        canvas.drawPath(barPath, paint)
    }

    private fun drawHorizontalGrid(
        canvas: Canvas,
        chartLeft: Float,
        chartRight: Float,
        rightEdge: Float,
        chartTop: Float,
        chartBottom: Float,
        topLabel: String,
        midLabel: String,
        zeroLabel: String
    ) {
        val midY = (chartTop + chartBottom) * 0.5f
        canvas.drawLine(chartLeft, chartTop, chartRight, chartTop, gridPaint)
        canvas.drawLine(chartLeft, midY, chartRight, midY, gridPaint)
        canvas.drawLine(chartLeft, chartBottom, chartRight, chartBottom, gridPaint)

        val fm = axisTextPaint.fontMetrics
        val textHalf = (fm.descent + fm.ascent) * 0.5f
        axisTextPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(topLabel, rightEdge, chartTop - textHalf, axisTextPaint)
        canvas.drawText(midLabel, rightEdge, midY - textHalf, axisTextPaint)
        canvas.drawText(zeroLabel, rightEdge, chartBottom - textHalf, axisTextPaint)
    }

    private fun drawXAxisLabels(
        canvas: Canvas,
        chartLeft: Float,
        chartRight: Float,
        baselineY: Float,
        startLabel: String,
        midLabel: String?,
        endLabel: String?
    ) {
        axisTextPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(startLabel, chartLeft, baselineY, axisTextPaint)

        if (endLabel != null) {
            axisTextPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(endLabel, chartRight, baselineY, axisTextPaint)
        }

        if (midLabel != null && (chartRight - chartLeft) > dp(140f)) {
            axisTextPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(midLabel, (chartLeft + chartRight) * 0.5f, baselineY, axisTextPaint)
        }
    }

    private fun drawEmptyState(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) {
        canvas.drawLine(left, bottom, right, bottom, gridPaint)
        val centerX = (left + right) * 0.5f
        val fm = emptyTextPaint.fontMetrics
        val centerY = (top + bottom) * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(emptyText, centerX, centerY, emptyTextPaint)
    }

    private fun formatTimestamp(formatter: SimpleDateFormat, epochSec: Long): String {
        if (epochSec <= 0L) return ""
        reusableDate.time = epochSec * 1000L
        return formatter.format(reusableDate)
    }

    private fun niceCeil(value: Long, base: Long): Long {
        if (value <= base) return base
        var unit = 1L
        while (unit <= Long.MAX_VALUE / base && unit * base <= value) {
            unit *= base
        }
        val scaled = value.toDouble() / unit.toDouble()
        val niceFactor = when {
            scaled <= 1.0 -> 1L
            scaled <= 2.0 -> 2L
            scaled <= 5.0 -> 5L
            scaled <= 10.0 -> 10L
            scaled <= 20.0 -> 20L
            scaled <= 50.0 -> 50L
            scaled <= 100.0 -> 100L
            scaled <= 200.0 -> 200L
            scaled <= 500.0 -> 500L
            else -> base
        }
        return if (unit > Long.MAX_VALUE / niceFactor) Long.MAX_VALUE else niceFactor * unit
    }

    private fun dp(value: Float): Float = value * density

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}
