package com.pocketspatial.browser

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import com.pocketspatial.models.SurfaceSpec
import kotlin.math.cos
import kotlin.math.sin

class ChromeState(
    val text: String,
    val canBack: Boolean,
    val canForward: Boolean,
    val progress: Int,
    val selected: Boolean
)

/** Paints the back / forward / refresh / address / close bar with plain Canvas calls. */
class ChromePainter(private val spec: SurfaceSpec) {
    private val bar = spec.barHeight.toFloat()
    private val enabled = Color.parseColor("#E8EAED")
    private val disabled = Color.parseColor("#6B6F76")
    private val accent = Color.parseColor("#4DA3FF")

    private val barPaint = Paint().apply { color = Color.parseColor("#202124") }
    private val fieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3C4043") }
    private val accentPaint = Paint().apply { color = accent }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = bar * 0.075f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = enabled
        textSize = bar * 0.38f
    }
    private val rect = RectF()
    private val path = Path()

    fun paint(canvas: Canvas, s: ChromeState) {
        canvas.drawColor(Color.WHITE)
        canvas.drawRect(0f, 0f, spec.width.toFloat(), bar, barPaint)

        val r = bar * 0.17f
        val cy = bar / 2f

        iconPaint.color = if (s.canBack) enabled else disabled
        chevron(canvas, bar * 0.5f, cy, r, left = true)
        iconPaint.color = if (s.canForward) enabled else disabled
        chevron(canvas, bar * 1.5f, cy, r, left = false)
        iconPaint.color = enabled
        refresh(canvas, bar * 2.5f, cy, r)
        close(canvas, spec.width - bar * 0.5f, cy, r)

        val pad = bar * 0.16f
        val left = bar * 3f + pad
        val right = spec.width - bar - pad
        rect.set(left, pad, right, bar - pad)
        val radius = (bar - 2 * pad) / 2f
        canvas.drawRoundRect(rect, radius, radius, fieldPaint)

        val avail = right - left - bar * 0.5f
        val txt = TextUtils.ellipsize(s.text, textPaint, avail, TextUtils.TruncateAt.END)
        val fm = textPaint.fontMetrics
        val ty = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(txt, 0, txt.length, left + bar * 0.25f, ty, textPaint)

        if (s.progress in 1..99) {
            canvas.drawRect(0f, bar - bar * 0.05f, spec.width * s.progress / 100f, bar, accentPaint)
        } else if (s.selected) {
            canvas.drawRect(0f, bar - bar * 0.03f, spec.width.toFloat(), bar, accentPaint)
        }
    }

    private fun chevron(c: Canvas, cx: Float, cy: Float, r: Float, left: Boolean) {
        val d = if (left) 1f else -1f
        path.reset()
        path.moveTo(cx + d * r * 0.6f, cy - r)
        path.lineTo(cx - d * r * 0.6f, cy)
        path.lineTo(cx + d * r * 0.6f, cy + r)
        c.drawPath(path, iconPaint)
    }

    private fun refresh(c: Canvas, cx: Float, cy: Float, r: Float) {
        rect.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(rect, -60f, 290f, false, iconPaint)
        val a = Math.toRadians(-60.0)
        val px = cx + r * cos(a).toFloat()
        val py = cy + r * sin(a).toFloat()
        fillPaint.color = iconPaint.color
        path.reset()
        path.moveTo(px - r * 0.1f, py - r * 0.65f)
        path.lineTo(px + r * 0.75f, py + r * 0.05f)
        path.lineTo(px - r * 0.3f, py + r * 0.45f)
        path.close()
        c.drawPath(path, fillPaint)
    }

    private fun close(c: Canvas, cx: Float, cy: Float, r: Float) {
        val k = r * 0.8f
        c.drawLine(cx - k, cy - k, cx + k, cy + k, iconPaint)
        c.drawLine(cx - k, cy + k, cx + k, cy - k, iconPaint)
    }
}
