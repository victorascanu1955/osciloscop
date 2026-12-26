package com.victor.osciloscop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class OscilloscopeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var ch1Enabled = true
    var ch2Enabled = true
    var ch1Ac = false
    var ch2Ac = false
    var ch1Probe = 1.0f
    var ch2Probe = 1.0f
    var ch1VDiv = 5.0f
    var ch2VDiv = 5.0f
    var ch1PosDiv = 0.0f
    var ch2PosDiv = 0.0f
    var timePerDivSec = 500e-6f
    var trigOnCh1 = true
    var trigRising = true
    var trigLevelV = 0.0f
    var onPosChanged: ((Int, Float) -> Unit)? = null
    var onTimeScaleStep: ((Int) -> Unit)? = null
    var onVertScaleStep: ((Int, Int) -> Unit)? = null

    private var activeDragCh = 0
    private var lastTouchY = 0f
    private var isPinching = false
    private var pinchStartDx = 0f
    private var pinchStartDy = 0f
    private var pinchTargetCh = 1
    private var lastTrigIdx = 0f
    private var lastDtSampleS = 0f

    private var ch1Samples = FloatArray(0)
    private var ch2Samples = FloatArray(0)
    private var dtUs: Long = 10000L

    private val bgPaint = Paint().apply { color = Color.parseColor("#0B1120") }
    private val gridPaint = Paint().apply {
        color = Color.parseColor("#1E293B")
        strokeWidth = 2f
    }
    private val axisPaint = Paint().apply {
        color = Color.parseColor("#334155")
        strokeWidth = 3f
    }
    private val ch1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E676")
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }
    private val ch2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }
    private val trigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        strokeWidth = 2.5f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textSize = 26f
    }

    private val path1 = Path()
    private val path2 = Path()

    fun updateData(dtUs: Long, ch1: FloatArray, ch2: FloatArray) {
        this.dtUs = max(1L, dtUs)
        this.ch1Samples = ch1
        this.ch2Samples = ch2
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val marginL = 24f
        val marginR = 24f
        val marginT = 20f
        val marginB = 20f
        val plotW = max(10f, w - marginL - marginR)
        val plotH = max(10f, h - marginT - marginB)

        val divsX = 10
        val divsY = 8
        for (i in 0..divsX) {
            val x = marginL + plotW * i / divsX
            canvas.drawLine(x, marginT, x, marginT + plotH, if (i == divsX / 2) axisPaint else gridPaint)
        }
        for (j in 0..divsY) {
            val y = marginT + plotH * j / divsY
            canvas.drawLine(marginL, y, marginL + plotW, y, if (j == divsY / 2) axisPaint else gridPaint)
        }

        // Trigger line
        val activeVDiv = (if (trigOnCh1) ch1VDiv * ch1Probe else ch2VDiv * ch2Probe)
        val activePosDiv = if (trigOnCh1) ch1PosDiv else ch2PosDiv
        val trigY = marginT + plotH * 0.5f - ((trigLevelV / activeVDiv) + activePosDiv) * (plotH / divsY)
        if (trigY in marginT..(marginT + plotH)) {
            canvas.drawLine(marginL, trigY, marginL + plotW, trigY, trigPaint)
        }

        if (ch1Samples.isEmpty() || ch2Samples.isEmpty()) {
            canvas.drawText("Conectati Arduino pe OTG sau porniti modul Demo", marginL + 30f, marginT + plotH / 2f, textPaint)
            return
        }

        val dtFrameS = dtUs * 1e-6f
        val dtSampleS = dtFrameS / ch1Samples.size
        val windowS = divsX * timePerDivSec

        val trigSource = if (trigOnCh1) ch1Samples else ch2Samples
        val trigIdx = findTriggerIndex(trigSource, trigRising, trigLevelV)
        lastTrigIdx = trigIdx
        lastDtSampleS = dtSampleS
        val tTrig = trigIdx * dtSampleS

        if (ch1Enabled) {
            drawTrace(canvas, ch1Samples, ch1VDiv * ch1Probe, ch1PosDiv, dtSampleS, tTrig, windowS, marginL, marginT, plotW, plotH, divsY, path1, ch1Paint)
            drawPosMarker(canvas, 1, ch1PosDiv, marginL, marginT, plotH, divsY, ch1Paint.color)
        }
        if (ch2Enabled) {
            drawTrace(canvas, ch2Samples, ch2VDiv * ch2Probe, ch2PosDiv, dtSampleS, tTrig, windowS, marginL, marginT, plotW, plotH, divsY, path2, ch2Paint)
            drawPosMarker(canvas, 2, ch2PosDiv, marginL, marginT, plotH, divsY, ch2Paint.color)
        }
    }

    private fun drawPosMarker(
        canvas: Canvas,
        ch: Int,
        posDiv: Float,
        ml: Float,
        mt: Float,
        ph: Float,
        divsY: Int,
        color: Int
    ) {
        val pxPerDivY = ph / divsY
        val y = min(mt + ph, max(mt, mt + ph * 0.5f - posDiv * pxPerDivY))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = 24f
            isFakeBoldText = true
        }
        canvas.drawText(if (ch == 1) "1>" else "2>", 2f, y + 8f, p)
    }

    private fun nearestTraceDistY(
        samples: FloatArray,
        vPerDiv: Float,
        posDiv: Float,
        touchX: Float,
        touchY: Float,
        ml: Float,
        mt: Float,
        pw: Float,
        ph: Float,
        divsY: Int
    ): Float {
        val pxPerDivY = ph / divsY
        val centerY = mt + ph * 0.5f
        val baseY = min(mt + ph, max(mt, centerY - posDiv * pxPerDivY))
        if (touchX < ml + 45f * resources.displayMetrics.density) {
            return abs(touchY - baseY)
        }
        if (samples.isEmpty() || lastDtSampleS <= 0f) {
            return abs(touchY - baseY)
        }
        val windowS = 10f * timePerDivSec
        val tCenter = ((touchX - ml) / pw).coerceIn(0f, 1f) * windowS
        val tHalf = (36f / pw) * windowS
        val idxMin = (lastTrigIdx + (tCenter - tHalf) / lastDtSampleS).toInt().coerceIn(0, samples.size - 1)
        val idxMax = (lastTrigIdx + (tCenter + tHalf) / lastDtSampleS).toInt().coerceIn(0, samples.size - 1)
        var best = abs(touchY - baseY)
        for (idx in idxMin..idxMax) {
            val y = min(mt + ph, max(mt, centerY - ((samples[idx] / vPerDiv) + posDiv) * pxPerDivY))
            val d = abs(touchY - y)
            if (d < best) best = d
        }
        return best
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val marginL = 24f
        val marginR = 24f
        val marginT = 20f
        val marginB = 20f
        val plotW = max(10f, width - marginL - marginR)
        val plotH = max(10f, height - marginT - marginB)
        val divsY = 8
        val pxPerDivY = plotH / divsY
        val hitRadiusPx = 55f * resources.displayMetrics.density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val d1 = if (ch1Enabled) nearestTraceDistY(ch1Samples, ch1VDiv * ch1Probe, ch1PosDiv, event.x, event.y, marginL, marginT, plotW, plotH, divsY) else Float.MAX_VALUE
                val d2 = if (ch2Enabled) nearestTraceDistY(ch2Samples, ch2VDiv * ch2Probe, ch2PosDiv, event.x, event.y, marginL, marginT, plotW, plotH, divsY) else Float.MAX_VALUE
                val bestDist = min(d1, d2)
                if (bestDist <= hitRadiusPx) {
                    activeDragCh = if (d1 <= d2) 1 else 2
                    lastTouchY = event.y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                activeDragCh = 0
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    activeDragCh = 0
                    isPinching = true
                    pinchStartDx = abs(event.getX(0) - event.getX(1))
                    pinchStartDy = abs(event.getY(0) - event.getY(1))
                    val midX = (event.getX(0) + event.getX(1)) * 0.5f
                    val midY = (event.getY(0) + event.getY(1)) * 0.5f
                    val d1 = if (ch1Enabled) nearestTraceDistY(ch1Samples, ch1VDiv * ch1Probe, ch1PosDiv, midX, midY, marginL, marginT, plotW, plotH, divsY) else Float.MAX_VALUE
                    val d2 = if (ch2Enabled) nearestTraceDistY(ch2Samples, ch2VDiv * ch2Probe, ch2PosDiv, midX, midY, marginL, marginT, plotW, plotH, divsY) else Float.MAX_VALUE
                    pinchTargetCh = if (d1 <= d2) 1 else 2
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPinching && event.pointerCount >= 2) {
                    val curDx = abs(event.getX(0) - event.getX(1))
                    val curDy = abs(event.getY(0) - event.getY(1))
                    val ddx = curDx - pinchStartDx
                    val ddy = curDy - pinchStartDy
                    val thresholdPx = 38f * resources.displayMetrics.density
                    if (abs(ddx) >= thresholdPx && abs(ddx) >= abs(ddy)) {
                        onTimeScaleStep?.invoke(if (ddx > 0f) -1 else 1)
                        pinchStartDx = curDx
                        pinchStartDy = curDy
                    } else if (abs(ddy) >= thresholdPx) {
                        onVertScaleStep?.invoke(pinchTargetCh, if (ddy > 0f) -1 else 1)
                        pinchStartDx = curDx
                        pinchStartDy = curDy
                    }
                    return true
                }
                if (activeDragCh == 1 || activeDragCh == 2) {
                    val dy = event.y - lastTouchY
                    lastTouchY = event.y
                    val dDiv = -dy / pxPerDivY
                    if (activeDragCh == 1) {
                        ch1PosDiv = min(4.0f, max(-4.0f, ch1PosDiv + dDiv))
                        onPosChanged?.invoke(1, ch1PosDiv)
                    } else {
                        ch2PosDiv = min(4.0f, max(-4.0f, ch2PosDiv + dDiv))
                        onPosChanged?.invoke(2, ch2PosDiv)
                    }
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount <= 2) {
                    isPinching = false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPinching = false
                if (activeDragCh != 0) {
                    activeDragCh = 0
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun drawTrace(
        canvas: Canvas,
        vals: FloatArray,
        vPerDiv: Float,
        posDiv: Float,
        dtSampleS: Float,
        tTrig: Float,
        windowS: Float,
        ml: Float,
        mt: Float,
        pw: Float,
        ph: Float,
        divsY: Int,
        path: Path,
        paint: Paint
    ) {
        path.reset()
        var started = false
        val pxPerDivY = ph / divsY
        val centerY = mt + ph * 0.5f
        for (i in vals.indices) {
            val t = i * dtSampleS - tTrig
            if (t < 0f || t > windowS) continue
            val x = ml + (t / windowS) * pw
            val y = min(mt + ph, max(mt, centerY - ((vals[i] / vPerDiv) + posDiv) * pxPerDivY))
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
        if (started) {
            canvas.drawPath(path, paint)
        }
    }

    fun hasTriggerHit(vals: FloatArray, rising: Boolean, level: Float): Boolean {
        if (vals.size < 4) return false
        val limit = (vals.size * 0.45f).toInt()
        for (i in 1 until limit) {
            val a = vals[i - 1]
            val b = vals[i]
            val hit = if (rising) (a < level && b >= level) else (a > level && b <= level)
            if (hit) return true
        }
        return false
    }

    private fun findTriggerIndex(vals: FloatArray, rising: Boolean, level: Float): Float {
        if (vals.size < 4) return 0f
        val limit = (vals.size * 0.40f).toInt()
        for (i in 1 until limit) {
            val a = vals[i - 1]
            val b = vals[i]
            val hit = if (rising) (a < level && b >= level) else (a > level && b <= level)
            if (hit) {
                val dv = b - a
                val frac = if (abs(dv) > 1e-6f) (level - a) / dv else 0f
                return (i - 1) + frac
            }
        }
        return 0f
    }
}
