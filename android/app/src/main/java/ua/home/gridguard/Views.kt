package ua.home.gridguard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Велика горизонтальна батарея: жовте заповнення зліва направо, відсотки інверсним кольором. */
class BatteryView(c: Context) : View(c) {
    var soc = 0f
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF232B33.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEF9F27.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5B6672.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF412402.toInt(); textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = RectF(2f, 2f, w - 2f, h - 2f)
        cv.drawRoundRect(r, 28f, 28f, bg)
        val fr = r.left + (r.width()) * (soc.coerceIn(0f, 100f) / 100f)
        cv.save()
        val p = Path(); p.addRoundRect(r, 28f, 28f, Path.Direction.CW)
        cv.clipPath(p)
        cv.drawRect(r.left, r.top, fr, r.bottom, fill)
        cv.restore()
        cv.drawRoundRect(r, 28f, 28f, edge)
        val txt = "${soc.toInt()}%"
        light.textSize = h * 0.5f; dark.textSize = h * 0.5f
        val y = h / 2f - (light.ascent() + light.descent()) / 2f
        cv.drawText(txt, w / 2f, y, light)
        cv.save(); cv.clipRect(0f, 0f, fr, h); cv.drawText(txt, w / 2f, y, dark); cv.restore()
    }
}

/** Графік по хвилинах: стовпчики потужності (помаранчеві — від батареї, сині — від мережі), зелена лінія заряду, червоні смуги без світла. */
class ChartView(c: Context) : View(c) {
    var pts: List<Db.Pt> = emptyList()
    var mode = 0            // 0 все, 1 тільки без світла, 2 тільки зі світлом
    var from = 0L
    var to = 0L
    var showSoc = true
    private val d = resources.displayMetrics.density
    private val pO = Paint().apply { color = 0xCCEF9F27.toInt() }
    private val pB = Paint().apply { color = 0xCC378ADD.toInt() }
    private val pR = Paint().apply { color = 0x30E24B4A }
    private val pL = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF63A02A.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.5f * d }
    private val pG = Paint().apply { color = 0x33FFFFFF }
    private val pT = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA5B1.toInt(); textSize = 11f * d }

    override fun onDraw(cv: Canvas) {
        val l = 38f * d; val b = 20f * d; val t = 6f * d
        val w = width - l - 6f * d; val h = height - b - t
        if (pts.isEmpty() || to <= from) { cv.drawText("Ще немає даних", l + 10f * d, t + h / 2, pT); return }
        var mx = 100.0
        for (p in pts) if (p.p > mx) mx = p.p
        mx = Math.ceil(mx / 100.0) * 100.0
        for (i in 0..2) { val y = t + h * i / 2f; cv.drawLine(l, y, l + w, y, pG) }
        cv.drawText("${mx.toInt()} Вт", 2f * d, t + 10f * d, pT)
        cv.drawText("0", 2f * d, t + h, pT)
        val span = (to - from).toDouble()
        val step = if (pts.size > 1) (pts[1].ts - pts[0].ts).coerceAtLeast(60) else 60L
        val bw = ((step / span) * w).toFloat().coerceAtLeast(1.5f)
        val path = Path(); var first = true
        for (p in pts) {
            val x = l + ((p.ts - from) / span * w).toFloat()
            if (!p.onGrid) cv.drawRect(x, t, x + bw, t + h, pR)
            val show = mode == 0 || (mode == 1 && !p.onGrid) || (mode == 2 && p.onGrid)
            if (show) {
                val bh = (p.p / mx * h).toFloat()
                cv.drawRect(x, t + h - bh, x + bw, t + h, if (p.onGrid) pB else pO)
            }
            if (showSoc && p.soc >= 0) {
                val y = t + h - (p.soc / 100.0 * h).toFloat()
                if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
            }
        }
        if (showSoc) cv.drawPath(path, pL)
        val f = SimpleDateFormat(if (to - from > 2 * 86400) "dd.MM" else "HH:mm", Locale.US)
        cv.drawText(f.format(Date(from * 1000)), l, height - 4f * d, pT)
        val mid = f.format(Date((from + to) / 2 * 1000))
        cv.drawText(mid, l + w / 2 - pT.measureText(mid) / 2, height - 4f * d, pT)
        val e = f.format(Date(to * 1000))
        cv.drawText(e, l + w - pT.measureText(e), height - 4f * d, pT)
    }
}
