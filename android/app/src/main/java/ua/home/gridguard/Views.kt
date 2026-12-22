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


/** Схема: ЛЕП (світлодіод) → інвертор → дім; батарея під інвертором. Точки біжать у бік потоку. */
class HouseView(c: Context) : View(c) {
    var gridOk = true; var gridV = 0; var soc = 0f
    var homeW = 0; var gridW = 0; var chargeW = 0; var battW = 0
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tx = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val GRN = 0xFF63D02A.toInt(); private val ORG = 0xFFEF9F27.toInt(); private val GRY = 0xFF9AA5B1.toInt()

    override fun onAttachedToWindow() { super.onAttachedToWindow(); postInvalidateOnAnimation() }

    private fun flow(cv: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, active: Boolean) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f * d; p.color = if (active) (color and 0x00FFFFFF) or 0x55000000 else 0x33FFFFFF
        cv.drawLine(x0, y0, x1, y1, p)
        if (!active) return
        p.style = Paint.Style.FILL; p.color = color
        val len = Math.hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
        val gap = 20f * d
        val ph = (System.currentTimeMillis() % 1300L) / 1300f
        var i = 0
        while (i < 60) {
            val f = ((i + ph) * gap) / len
            if (f > 1f) break
            cv.drawCircle(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, 3.2f * d, p)
            i++
        }
    }

    private fun label(cv: Canvas, t: String, x: Float, y: Float, color: Int, size: Float = 12f) {
        tx.color = color; tx.textSize = size * d; cv.drawText(t, x, y, tx)
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val px = w * 0.10f; val ix = w * 0.5f; val hx = w * 0.90f
        val y1 = h * 0.34f; val y2 = h * 0.82f
        // --- ЛЕП
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f * d; p.color = if (gridOk) 0xFFD8DEE4.toInt() else 0xFF5B6672.toInt()
        val top = y1 - 40f * d; val bot = y1 + 34f * d
        cv.drawLine(px, top, px - 15f * d, bot, p); cv.drawLine(px, top, px + 15f * d, bot, p)
        cv.drawLine(px - 10f * d, y1 + 2f * d, px + 10f * d, y1 + 2f * d, p)
        cv.drawLine(px - 13f * d, y1 + 20f * d, px + 13f * d, y1 + 20f * d, p)
        cv.drawLine(px - 13f * d, top + 12f * d, px + 13f * d, top + 12f * d, p)
        val led = if (gridOk) GRN else 0xFFE24B4A.toInt()
        val pulse = 0.5f + 0.5f * Math.sin(System.currentTimeMillis() / 350.0).toFloat()
        p.style = Paint.Style.FILL; p.color = (led and 0x00FFFFFF) or ((40 + 60 * pulse).toInt() shl 24)
        cv.drawCircle(px, top - 4f * d, 12f * d, p)
        p.color = led; cv.drawCircle(px, top - 4f * d, 5.5f * d, p)
        label(cv, if (gridOk) "$gridV V" else "немає", px, bot + 17f * d, Color.WHITE, 13f)
        // --- інвертор
        val iw = 30f * d; val ih = 26f * d
        val ir = RectF(ix - iw, y1 - ih, ix + iw, y1 + ih)
        p.style = Paint.Style.FILL; p.color = 0xFF232B33.toInt(); cv.drawRoundRect(ir, 10f * d, 10f * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = if (gridOk) 0xFF378ADD.toInt() else ORG; cv.drawRoundRect(ir, 10f * d, 10f * d, p)
        label(cv, "~ = ~", ix, y1 + 2f * d, Color.WHITE, 15f)
        label(cv, "інвертор", ix, y1 + ih + 14f * d, GRY, 11f)
        // --- дім
        val hw = 30f * d
        val roof = Path().apply { moveTo(hx - hw - 5f * d, y1 - 4f * d); lineTo(hx, y1 - 34f * d); lineTo(hx + hw + 5f * d, y1 - 4f * d); close() }
        p.style = Paint.Style.FILL; p.color = 0xFF2C363F.toInt(); cv.drawPath(roof, p); cv.drawRect(hx - hw, y1 - 4f * d, hx + hw, y1 + 26f * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = 0xFF378ADD.toInt(); cv.drawPath(roof, p); cv.drawRect(hx - hw, y1 - 4f * d, hx + hw, y1 + 26f * d, p)
        label(cv, "≈ $homeW Вт", hx, y1 + 16f * d, Color.WHITE, 12f)
        label(cv, "дім", hx, y1 + 42f * d, GRY, 11f)
        // --- батарея під інвертором
        val bw = 46f * d; val bh = 24f * d
        val br = RectF(ix - bw, y2 - bh / 2, ix + bw, y2 + bh / 2)
        p.style = Paint.Style.FILL; p.color = 0xFF232B33.toInt(); cv.drawRoundRect(br, 7f * d, 7f * d, p)
        p.color = if (soc < 20f) 0xFFE24B4A.toInt() else ORG
        cv.drawRoundRect(RectF(br.left, br.top, br.left + br.width() * soc.coerceIn(0f, 100f) / 100f, br.bottom), 7f * d, 7f * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = GRY; cv.drawRoundRect(br, 7f * d, 7f * d, p)
        p.style = Paint.Style.FILL; cv.drawRect(br.right, y2 - 6f * d, br.right + 4f * d, y2 + 6f * d, p)
        label(cv, "${soc.toInt()}%", ix, y2 + 5f * d, Color.WHITE, 13f)
        // --- потоки
        flow(cv, px + 24f * d, y1, ix - iw - 4f * d, y1, GRN, gridOk)
        if (gridOk) label(cv, "$gridW Вт", (px + 24f * d + ix - iw) / 2, y1 - 10f * d, GRN, 12f)
        flow(cv, ix + iw + 4f * d, y1, hx - hw - 8f * d, y1, if (gridOk) GRN else ORG, true)
        label(cv, "$homeW Вт", (ix + iw + hx - hw) / 2, y1 - 10f * d, if (gridOk) GRN else ORG, 12f)
        val vy0 = y1 + ih + 18f * d; val vy1 = y2 - bh / 2 - 4f * d
        if (gridOk && chargeW > 50) {
            flow(cv, ix, vy0, ix, vy1, GRN, true)
            label(cv, "+$chargeW Вт", ix + 46f * d, (vy0 + vy1) / 2 + 4f * d, GRN, 12f)
        } else if (!gridOk && battW > 0) {
            flow(cv, ix, vy1, ix, vy0, ORG, true)
            label(cv, "−$battW Вт", ix + 46f * d, (vy0 + vy1) / 2 + 4f * d, ORG, 12f)
        } else {
            flow(cv, ix, vy0, ix, vy1, GRY, false)
            label(cv, "резерв", ix + 40f * d, (vy0 + vy1) / 2 + 4f * d, GRY, 11f)
        }
        postInvalidateOnAnimation()
    }
}


/** Кільце заряду з трьома рядками тексту всередині. */
class RingView(c: Context) : View(c) {
    var soc = 0f; var color = 0xFF2FD6A0.toInt()
    var t1 = ""; var t2 = ""; var t3 = ""; var t2c = 0xFF2FD6A0.toInt()
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tx = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val sw = 11f * d
        val r = Math.min(w, h) / 2f - sw
        val rc = RectF(w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r)
        p.style = Paint.Style.STROKE; p.strokeWidth = sw; p.strokeCap = Paint.Cap.ROUND
        p.color = 0xFF232B33.toInt(); cv.drawArc(rc, -90f, 360f, false, p)
        p.color = color; cv.drawArc(rc, -90f, 360f * soc.coerceIn(0f, 100f) / 100f, false, p)
        tx.color = Color.WHITE; tx.textSize = 34f * d; cv.drawText(t1, w / 2, h / 2 + 2f * d, tx)
        tx.color = t2c; tx.textSize = 11f * d; cv.drawText(t2, w / 2, h / 2 + 22f * d, tx)
        tx.color = 0xFF9AA5B1.toInt(); tx.textSize = 10f * d; cv.drawText(t3, w / 2, h / 2 + 38f * d, tx)
    }
}

/** Маленький графік-лінія з заливкою. */
class SparkView(c: Context) : View(c) {
    var vals: DoubleArray = DoubleArray(0); var color = 0xFF2FD6A0.toInt()
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(cv: Canvas) {
        if (vals.size < 2) return
        val w = width.toFloat(); val h = height.toFloat()
        val mx = Math.max(vals.maxOrNull() ?: 1.0, 1.0); val mn = 0.0
        val path = Path()
        for (i in vals.indices) {
            val x = w * i / (vals.size - 1); val y = h - 3f * d - ((vals[i] - mn) / (mx - mn)).toFloat() * (h - 6f * d)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val fill = Path(path); fill.lineTo(w, h); fill.lineTo(0f, h); fill.close()
        p.style = Paint.Style.FILL; p.color = (color and 0x00FFFFFF) or 0x33000000; cv.drawPath(fill, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = color; p.strokeJoin = Paint.Join.ROUND; cv.drawPath(path, p)
    }
}

/** Схема: мережа → інвертор → батарея, і з інвертора вниз до дому. */
class FlowView(c: Context) : View(c) {
    var gridOk = true; var gridV = 0; var soc = 0f
    var homeW = 0; var passW = 0; var chargeW = 0; var battW = 0
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tx = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val GRN = 0xFF2FD6A0.toInt(); private val ORG = 0xFFEF9F27.toInt(); private val GRY = 0xFF9AA5B1.toInt()
    override fun onAttachedToWindow() { super.onAttachedToWindow(); postInvalidateOnAnimation() }

    private fun seg(cv: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, on: Boolean) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * d; p.color = if (on) (color and 0x00FFFFFF) or 0x55000000 else 0x33FFFFFF
        cv.drawLine(x0, y0, x1, y1, p)
        if (!on) return
        p.style = Paint.Style.FILL; p.color = color
        val len = Math.hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
        val gap = 14f * d; val ph = (System.currentTimeMillis() % 1100L) / 1100f
        var i = 0
        while (i < 40) { val f = ((i + ph) * gap) / len; if (f > 1f) break; cv.drawCircle(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, 2.6f * d, p); i++ }
    }
    private fun txt(cv: Canvas, t: String, x: Float, y: Float, color: Int, size: Float) { tx.color = color; tx.textSize = size * d; cv.drawText(t, x, y, tx) }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val x1 = w * 0.12f; val x2 = w * 0.5f; val x3 = w * 0.88f
        val y1 = h * 0.2f; val y2 = h * 0.74f
        val on = if (gridOk) GRN else ORG
        // ЛЕП
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = if (gridOk) GRN else 0xFF5B6672.toInt()
        cv.drawLine(x1, y1 - 14f * d, x1 - 9f * d, y1 + 14f * d, p); cv.drawLine(x1, y1 - 14f * d, x1 + 9f * d, y1 + 14f * d, p)
        cv.drawLine(x1 - 7f * d, y1 - 2f * d, x1 + 7f * d, y1 - 2f * d, p); cv.drawLine(x1 - 8f * d, y1 + 7f * d, x1 + 8f * d, y1 + 7f * d, p)
        txt(cv, "МЕРЕЖА", x1, y1 + 27f * d, GRY, 9f); txt(cv, if (gridOk) "$gridV V" else "немає", x1, y1 + 40f * d, Color.WHITE, 11f)
        // інвертор
        val rc = RectF(x2 - 15f * d, y1 - 14f * d, x2 + 15f * d, y1 + 14f * d)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = if (gridOk) 0xFF378ADD.toInt() else ORG; cv.drawRoundRect(rc, 6f * d, 6f * d, p)
        cv.drawLine(rc.left + 4f * d, rc.bottom - 4f * d, rc.right - 4f * d, rc.top + 4f * d, p)
        txt(cv, "ІНВЕРТОР", x2, y1 + 27f * d, GRY, 9f); txt(cv, fmt(if (gridOk) passW else homeW), x2, y1 + 40f * d, Color.WHITE, 11f)
        // батарея
        val br = RectF(x3 - 14f * d, y1 - 8f * d, x3 + 12f * d, y1 + 8f * d)
        p.style = Paint.Style.STROKE; p.color = GRY; cv.drawRoundRect(br, 3f * d, 3f * d, p)
        p.style = Paint.Style.FILL; cv.drawRect(br.right, y1 - 3f * d, br.right + 3f * d, y1 + 3f * d, p)
        p.color = if (soc < 20f) 0xFFE24B4A.toInt() else GRN
        cv.drawRect(br.left + 2f * d, br.top + 2f * d, br.left + 2f * d + (br.width() - 4f * d) * soc.coerceIn(0f, 100f) / 100f, br.bottom - 2f * d, p)
        txt(cv, "БАТАРЕЯ", x3, y1 + 27f * d, GRY, 9f); txt(cv, "${soc.toInt()}%", x3, y1 + 40f * d, Color.WHITE, 11f)
        // дім
        val hy = y2
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d; p.color = 0xFF378ADD.toInt()
        val roof = Path().apply { moveTo(x3 - 14f * d, hy - 2f * d); lineTo(x3, hy - 14f * d); lineTo(x3 + 14f * d, hy - 2f * d) }
        cv.drawPath(roof, p); cv.drawRect(x3 - 10f * d, hy - 2f * d, x3 + 10f * d, hy + 10f * d, p)
        txt(cv, "БУДИНОК", x3, hy + 24f * d, GRY, 9f); txt(cv, fmt(homeW), x3, hy + 37f * d, Color.WHITE, 11f)
        // потоки
        seg(cv, x1 + 14f * d, y1, x2 - 20f * d, y1, GRN, gridOk)
        if (gridOk && chargeW > 50) seg(cv, x2 + 20f * d, y1, x3 - 20f * d, y1, GRN, true)
        else if (!gridOk && battW > 0) seg(cv, x3 - 20f * d, y1, x2 + 20f * d, y1, ORG, true)
        else seg(cv, x2 + 20f * d, y1, x3 - 20f * d, y1, GRY, false)
        // інвертор → вниз → вправо до дому
        val ey = hy + 4f * d
        seg(cv, x2, y1 + 18f * d, x2, ey, on, true)
        seg(cv, x2, ey, x3 - 18f * d, ey, on, true)
        postInvalidateOnAnimation()
    }
    private fun fmt(w: Int) = if (w >= 1000) "%.2f кВт".format(w / 1000.0).replace('.', ',') else "$w Вт"
}
