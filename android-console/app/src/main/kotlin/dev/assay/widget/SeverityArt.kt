package dev.assay.widget

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.asystemofcells.widgetkit.Art

/** Four bars, SEV1 at the top. SEV1 and SEV2 stop a release, so they are filled; the others are outlines. The count stands beside each. */
class SeverityArt(private val counts: List<Int>) : Art {
    override fun aspect(): Float = 1.15f

    override fun draw(canvas: Canvas, w: Int, h: Int, dp: Float, night: Boolean) {
        val ink = if (night) 0xFFECE8E4.toInt() else 0xFF17171C.toInt()
        val quiet = if (night) 0xFFB0ACA9.toInt() else 0xFF4D4D57.toInt()
        val row = h / counts.size.toFloat()
        val bar = minOf(row * 0.5f, 14 * dp)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textSize = minOf(13 * dp, row * 0.62f) }
        val left = text.measureText("4") + 8 * dp
        val room = w - left - text.measureText("9".repeat(counts.max().toString().length)) - 8 * dp
        val most = counts.max().coerceAtLeast(1)
        counts.forEachIndexed { i, n ->
            val mid = row * (i + 0.5f)
            val base = mid - (text.ascent() + text.descent()) / 2
            text.color = quiet
            canvas.drawText((i + 1).toString(), 0f, base, text)
            // Nothing found is a thin mark, not a short bar.
            val long = if (n == 0) 2 * dp else maxOf(bar, room * n / most)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; strokeWidth = 1.5f * dp; style = if (i < 2 || n == 0) Paint.Style.FILL else Paint.Style.STROKE }
            val inset = if (p.style == Paint.Style.STROKE) p.strokeWidth / 2 else 0f
            val round = minOf(4 * dp, long / 2)
            canvas.drawRoundRect(RectF(left + inset, mid - bar / 2 + inset, left + long - inset, mid + bar / 2 - inset), round, round, p)
            text.color = ink
            canvas.drawText(n.toString(), left + long + 6 * dp, base, text)
        }
    }
}
