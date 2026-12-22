package ua.home.gridguard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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


/** Будиночок: опора (світлодіод горить, коли є світло) → дім ← → батарея. Лінії живі: точки біжать у бік потоку. */
class HouseView(c: Context) : View(c) {
    var gridOk = true; var gridV = 0; var soc = 0f
    var homeW = 0; var gridW = 0; var chargeW = 0; var battW = 0
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tx = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); postInvalidateOnAnimation() }

    private fun flow(cv: Canvas, x0: Float, x1: Float, y: Float, color: Int, active: Boolean) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f * d; p.color = if (active) (color and 0x00FFFFFF) or 0x55000000 else 0x33FFFFFF
        cv.drawLine(x0, y, x1, y, p)
        if (!active) return
        p.style = Paint.Style.FILL; p.color = color
        val len = x1 - x0; val gap = 22f * d
        val ph = (System.currentTimeMillis() % 1400L) / 1400f
        var i = 0
        while (i < 60) {
            val f = ((i + ph) * gap) / Math.abs(len)
            if (f > 1f) break
            cv.drawCircle(x0 + len * f, y, 3.2f * d, p)
            i++
        }
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cy = h * 0.52f
        val px = w * 0.11f; val hx = w * 0.5f; val bx = w * 0.89f
        // --- опора
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f * d; p.color = if (gridOk) 0xFFD8DEE4.toInt() else 0xFF5B6672.toInt()
        val top = cy - 46f * d; val bot = cy + 36f * d
        cv.drawLine(px, top, px - 16f * d, bot, p); cv.drawLine(px, top, px + 16f * d, bot, p)
        cv.drawLine(px - 11f * d, cy + 4f * d, px + 11f * d, cy + 4f * d, p)
        cv.drawLine(px - 14f * d, cy + 22f * d, px + 14f * d, cy + 22f * d, p)
        cv.drawLine(px - 14f * d, top + 14f * d, px + 14f * d, top + 14f * d, p)
        // світлодіод
        val led = if (gridOk) 0xFF63D02A.toInt() else 0xFFE24B4A.toInt()
        val pulse = 0.5f + 0.5f * Math.sin(System.currentTimeMillis() / 350.0).toFloat()
        p.style = Paint.Style.FILL; p.color = (led and 0x00FFFFFF) or ((40 + 60 * pulse).toInt() shl 24)
        cv.drawCircle(px, top - 4f * d, 12f * d, p)
        p.color = led; cv.drawCircle(px, top - 4f * d, 5.5f * d, p)
        tx.color = Color.WHITE; tx.textSize = 13f * d
        cv.drawText(if (gridOk) "$gridV V" else "немає", px, bot + 18f * d, tx)
        if (gridOk) { tx.textSize = 11f * d; tx.color = 0xFF9AA5B1.toInt(); cv.drawText("$gridW Вт", px, bot + 33f * d, tx) }
        // --- дім
        val hw = 46f * d
        val roof = Path().apply { moveTo(hx - hw - 6f * d, cy - 8f * d); lineTo(hx, cy - 52f * d); lineTo(hx + hw + 6f * d, cy - 8f * d); close() }
        p.style = Paint.Style.FILL; p.color = 0xFF232B33.toInt(); cv.drawPath(roof, p)
        p.color = 0xFF2C363F.toInt(); cv.drawRect(hx - hw, cy - 8f * d, hx + hw, cy + 40f * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = if (gridOk) 0xFF378ADD.toInt() else 0xFFEF9F27.toInt()
        cv.drawPath(roof, p); cv.drawRect(hx - hw, cy - 8f * d, hx + hw, cy + 40f * d, p)
        tx.color = Color.WHITE; tx.textSize = 17f * d
        cv.drawText("≈ $homeW Вт", hx, cy + 14f * d, tx)
        tx.textSize = 11f * d; tx.color = 0xFF9AA5B1.toInt(); cv.drawText("дім · натисни", hx, cy + 31f * d, tx)
        // --- батарея
        val bw = 30f * d; val bh = 62f * d
        val br = RectF(bx - bw / 2, cy - bh / 2 - 4f * d, bx + bw / 2, cy + bh / 2 - 4f * d)
        p.style = Paint.Style.FILL; p.color = 0xFF232B33.toInt(); cv.drawRoundRect(br, 6f * d, 6f * d, p)
        val fh = br.height() * soc.coerceIn(0f, 100f) / 100f
        p.color = if (soc < 20f) 0xFFE24B4A.toInt() else 0xFFEF9F27.toInt()
        cv.drawRoundRect(RectF(br.left, br.bottom - fh, br.right, br.bottom), 6f * d, 6f * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = 0xFF9AA5B1.toInt(); cv.drawRoundRect(br, 6f * d, 6f * d, p)
        p.style = Paint.Style.FILL; cv.drawRect(bx - 8f * d, br.top - 4f * d, bx + 8f * d, br.top, p)
        tx.color = Color.WHITE; tx.textSize = 13f * d; cv.drawText("${soc.toInt()}%", bx, br.bottom + 18f * d, tx)
        val bl = when { gridOk && chargeW > 50 -> "+$chargeW Вт"; !gridOk && battW > 0 -> "−$battW Вт"; else -> "резерв" }
        tx.textSize = 11f * d; tx.color = if (gridOk && chargeW > 50) 0xFF63D02A.toInt() else if (!gridOk) 0xFFEF9F27.toInt() else 0xFF9AA5B1.toInt()
        cv.drawText(bl, bx, br.bottom + 33f * d, tx)
        // --- потоки
        flow(cv, px + 22f * d, hx - hw - 10f * d, cy + 18f * d, 0xFF63D02A.toInt(), gridOk)
        if (gridOk && chargeW > 50) flow(cv, hx + hw + 10f * d, bx - bw / 2 - 8f * d, cy + 18f * d, 0xFF63D02A.toInt(), true)
        else if (!gridOk && battW > 0) flow(cv, bx - bw / 2 - 8f * d, hx + hw + 10f * d, cy + 18f * d, 0xFFEF9F27.toInt(), true)
        else flow(cv, hx + hw + 10f * d, bx - bw / 2 - 8f * d, cy + 18f * d, 0xFF9AA5B1.toInt(), false)
        postInvalidateOnAnimation()
    }
}
