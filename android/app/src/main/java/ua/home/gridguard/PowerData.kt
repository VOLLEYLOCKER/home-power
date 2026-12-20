package ua.home.gridguard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Потужність по розетках: онлайн (кільце в пам'яті) і історія (таблиця sk у базі). */
object PowerData {
    /** w[k][i] — потужність розетки k у момент i, Вт; chg — зарядка батарей; inv — навантаження за даними інвертора. */
    class Series(val ids: List<String>, val names: List<String>, val t: LongArray, val w: Array<DoubleArray>, val chg: DoubleArray, val inv: DoubleArray)

    fun live(ctx: Context, n: Int): Series {
        val devs = Devices.list(ctx)
        val snap: List<Shared.Sample> = synchronized(Shared.ring) { Shared.ring.takeLast(n) }
        val m = snap.size
        val t = LongArray(m) { snap[it].ts }
        val w = Array(devs.size) { k -> DoubleArray(m) { i -> snap[i].w.getOrElse(k) { 0.0 } } }
        val chg = DoubleArray(m) { snap[it].chg.toDouble() }
        val inv = DoubleArray(m) { snap[it].inv.toDouble() }
        return Series(devs.map { it.id }, devs.map { it.name }, t, w, chg, inv)
    }

    fun hist(ctx: Context, from: Long, to: Long, step: Long): Series {
        val devs = Devices.list(ctx)
        val rows = Db.get(ctx).skRows(from, to, step)
        val buckets = rows.map { it.first }.distinct().sorted()
        val idx = HashMap<Long, Int>()
        buckets.forEachIndexed { i, b -> idx[b] = i }
        val n = buckets.size
        val w = Array(devs.size) { DoubleArray(n) }
        val chg = DoubleArray(n); val inv = DoubleArray(n)
        val pos = HashMap<String, Int>()
        devs.forEachIndexed { i, d -> pos[d.id] = i }
        for (r in rows) {
            val i = idx[r.first] ?: continue
            when (r.second) {
                "_chg" -> chg[i] = r.third
                "_inv" -> inv[i] = r.third
                else -> { val k = pos[r.second]; if (k != null) w[k][i] = r.third }
            }
        }
        return Series(devs.map { it.id }, devs.map { it.name }, LongArray(n) { buckets[it] }, w, chg, inv)
    }

    private fun arr(d: DoubleArray): JSONArray { val a = JSONArray(); for (x in d) a.put(Math.round(x * 10) / 10.0); return a }

    fun toJson(s: Series): JSONObject {
        val o = JSONObject()
        o.put("ids", JSONArray(s.ids)); o.put("n", JSONArray(s.names))
        val t = JSONArray(); for (x in s.t) t.put(x); o.put("t", t)
        val w = JSONArray(); for (r in s.w) w.put(arr(r)); o.put("w", w)
        o.put("c", arr(s.chg)); o.put("p", arr(s.inv))
        return o
    }

    fun fromJson(o: JSONObject): Series {
        val ids = ArrayList<String>(); val names = ArrayList<String>()
        val ia = o.getJSONArray("ids"); val na = o.getJSONArray("n")
        for (i in 0 until ia.length()) { ids.add(ia.getString(i)); names.add(na.getString(i)) }
        val ta = o.getJSONArray("t")
        val t = LongArray(ta.length()) { ta.getLong(it) }
        val wa = o.getJSONArray("w")
        val w = Array(wa.length()) { k -> val r = wa.getJSONArray(k); DoubleArray(r.length()) { r.getDouble(it) } }
        val ca = o.getJSONArray("c"); val pa = o.getJSONArray("p")
        return Series(ids, names, t, w, DoubleArray(ca.length()) { ca.getDouble(it) }, DoubleArray(pa.length()) { pa.getDouble(it) })
    }
}

/** Графік з накопиченням: кожен прилад — свій колір, зверху сірим — зарядка батарей, біла лінія — навантаження за даними інвертора. */
class PowerChart(ctx: Context) : View(ctx) {
    var s: PowerData.Series? = null
    var colors: IntArray = intArrayOf(0xFFEF9F27.toInt())
    private val dm = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dm; color = 0xFFFFFFFF.toInt() }
    private val grid = Paint().apply { color = 0xFF2E3740.toInt(); strokeWidth = 1f }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA5B1.toInt(); textSize = 10.5f * dm }

    private fun nice(v: Double): Double {
        for (x in doubleArrayOf(50.0, 100.0, 200.0, 300.0, 400.0, 500.0, 750.0, 1000.0, 1500.0, 2000.0, 3000.0, 4000.0, 5000.0, 6000.0)) if (v * 1.05 <= x) return x
        return Math.ceil(v * 1.05 / 1000.0) * 1000.0
    }

    override fun onDraw(c: Canvas) {
        val d = s
        val W = width.toFloat(); val H = height.toFloat()
        val l = 40f * dm; val r = 6f * dm; val tp = 6f * dm; val bt = 18f * dm
        val pw = W - l - r; val ph = H - tp - bt
        if (d == null || d.t.size < 2) { c.drawText("Немає даних", l, H / 2, txt); return }
        val n = d.t.size; val k = d.w.size
        var mx = 10.0
        for (i in 0 until n) {
            var sum = d.chg[i]
            for (j in 0 until k) sum += d.w[j][i]
            if (sum > mx) mx = sum
            if (d.inv[i] > mx) mx = d.inv[i]
        }
        val top = nice(mx)
        val t0 = d.t[0]; val span = maxOf(1L, d.t[n - 1] - t0).toDouble()
        fun x(i: Int) = (l + pw * ((d.t[i] - t0) / span)).toFloat()
        fun y(v: Double) = (tp + ph * (1.0 - v / top)).toFloat()
        for (g in 0..2) {
            val v = top * g / 2
            c.drawLine(l, y(v), W - r, y(v), grid)
            c.drawText("${v.toInt()} Вт", 2f * dm, y(v) + 4f * dm, txt)
        }
        val cum = DoubleArray(n)
        for (j in 0..k) {
            val vals = if (j < k) d.w[j] else d.chg
            val p = Path()
            p.moveTo(x(0), y(cum[0] + vals[0]))
            for (i in 1 until n) p.lineTo(x(i), y(cum[i] + vals[i]))
            for (i in n - 1 downTo 0) p.lineTo(x(i), y(cum[i]))
            p.close()
            fill.color = if (j < k) colors[j % colors.size] else 0xFF6B7683.toInt()
            fill.alpha = 215
            c.drawPath(p, fill)
            for (i in 0 until n) cum[i] += vals[i]
        }
        var any = false
        for (i in 0 until n) if (d.inv[i] > 0) any = true
        if (any) {
            val p = Path()
            p.moveTo(x(0), y(d.inv[0]))
            for (i in 1 until n) p.lineTo(x(i), y(d.inv[i]))
            c.drawPath(p, line)
        }
        val f = SimpleDateFormat(if (span > 36 * 3600) "dd.MM HH:mm" else "HH:mm", Locale.US)
        c.drawText(f.format(Date(d.t[0] * 1000)), l, H - 3f * dm, txt)
        val e = f.format(Date(d.t[n - 1] * 1000))
        c.drawText(e, W - r - txt.measureText(e), H - 3f * dm, txt)
    }
}
