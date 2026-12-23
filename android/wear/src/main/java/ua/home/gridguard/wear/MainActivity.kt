package ua.home.gridguard.wear

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/** Годинник Galaxy Watch (Wear OS): стан станції й керування розетками. Дані — з сервера вдома (Wi-Fi/Tailscale) або через ntfy. */
class MainActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private var busy = false
    private var last: JSONObject? = null
    private var err = ""
    private var viaTs = false
    private var running = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val sv = ScrollView(this).apply { setBackgroundColor(Color.BLACK); isVerticalScrollBarEnabled = false }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(18), dp(26), dp(18), dp(36)) }
        sv.addView(root, ViewGroupLP())
        setContentView(sv)
        draw()
    }

    private fun ViewGroupLP() = android.view.ViewGroup.LayoutParams(-1, -2)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun prefs() = getSharedPreferences("cfg", Context.MODE_PRIVATE)

    override fun onResume() { super.onResume(); running = true; tick() }
    override fun onPause() { super.onPause(); running = false; h.removeCallbacksAndMessages(null) }

    private fun tick() {
        if (!running) return
        poll()
        h.postDelayed({ tick() }, 5000)
    }

    private fun get(path: String, ms: Int): JSONObject? {
        val p = prefs(); val tp = p.getString("topic", "") ?: ""
        val order = if (viaTs) listOf(true, false) else listOf(false, true)
        for (ts in order) {
            val ip = (if (ts) p.getString("tsip", "") else p.getString("hubip", "")) ?: ""
            if (ip.isEmpty()) continue
            try {
                val c = URL("http://$ip:8787$path" + (if (path.contains('?')) "&" else "?") + "k=" + URLEncoder.encode(tp, "UTF-8")).openConnection() as HttpURLConnection
                c.connectTimeout = 1500; c.readTimeout = ms
                if (c.responseCode == 200) { val j = JSONObject(c.inputStream.bufferedReader().readText()); viaTs = ts; return j }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun ntfyLast(tp: String): JSONObject? {
        val c = URL("https://ntfy.sh/$tp/json?poll=1&since=12h").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        if (c.responseCode !in 200..299) return null
        var out: JSONObject? = null
        c.inputStream.bufferedReader().useLines { seq -> for (l in seq) { if (l.isBlank()) continue
            try { val o = JSONObject(l); if (o.optString("event") == "message") out = JSONObject(o.optString("message")) } catch (_: Exception) {} } }
        return out
    }

    private fun poll() {
        if (busy) return
        val tp = prefs().getString("topic", "") ?: ""
        if (tp.isBlank()) { err = "Відкрийте GridGuard на телефоні: код передасться на годинник"; draw(); return }
        busy = true
        thread {
            var j = get("/s", 5000)
            if (j == null || !j.has("t")) {
                j = try { ntfyLast(tp) } catch (e: Exception) { err = "Немає зв'язку"; null }
            }
            if (j != null && j.has("t")) { last = j; err = "" } else if (err.isEmpty()) err = "Немає даних від сервера"
            busy = false
            h.post { draw() }
        }
    }

    private fun cmd(id: String, on: Boolean) {
        thread {
            val j = get("/c?id=" + URLEncoder.encode(id, "UTF-8") + "&on=" + (if (on) 1 else 0), 10000)
            if (j != null && j.has("t")) last = j
            else try {
                val tp = prefs().getString("topic", "") ?: ""
                val c = URL("https://ntfy.sh/$tp-cmd").openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8000
                c.outputStream.use { it.write(JSONObject().put("id", id).put("on", on).toString().toByteArray()) }
                c.responseCode
            } catch (_: Exception) {}
            Thread.sleep(1500)
            h.post { poll() }
        }
    }

    private fun tv(t: String, sp: Float, col: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(col); gravity = Gravity.CENTER; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun box(bg: Int, stroke: Int? = null, r: Int = 22): GradientDrawable = GradientDrawable().apply { setColor(bg); cornerRadius = dp(r).toFloat(); if (stroke != null) setStroke(dp(3), stroke) }

    private fun dur(sec: Long): String { val m = sec / 60; return if (m >= 60) "${m / 60} г ${m % 60} хв" else "$m хв" }

    private fun draw() {
        root.removeAllViews()
        val j = last
        if (j == null) { root.addView(tv(err.ifEmpty { "Завантаження…" }, 13f, Color.LTGRAY)); return }
        val ok = j.optBoolean("ok"); val soc = j.optDouble("soc"); val now = System.currentTimeMillis() / 1000
        val age = now - j.optLong("t")
        // плашка
        val pl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8))
            background = if (ok) box(0xFFFACC15.toInt()) else box(0xFF140808.toInt(), 0xFFEF4444.toInt()) }
        pl.addView(tv(if (ok) "СВІТЛО Є" else "СВІТЛА НЕМАЄ", 17f, if (ok) 0xFF1A1300.toInt() else Color.WHITE, true))
        val o = j.optLong("o", 0)
        if (!ok && o > 0) pl.addView(tv("вже " + dur(now - o), 11f, 0xFFFCA5A5.toInt()))
        root.addView(pl, LinearLayout.LayoutParams(-1, -2))
        // батарея
        val col = when { soc > 75 -> 0xFF2CE59B; soc > 50 -> 0xFFA3E635; soc > 25 -> 0xFFF59E0B; else -> 0xFFEF4444 }.toInt()
        root.addView(tv("${soc.toInt()}%", 40f, col, true).apply { setPadding(0, dp(6), 0, 0) })
        root.addView(tv("%.1f В · %d Вт".format(j.optDouble("b"), j.optInt("p")).replace('.', ','), 13f, 0xFF8FA3B5.toInt()))
        if (!ok) {
            val left = j.optInt("left", 0)
            if (left > 0) { root.addView(tv("до розряду", 10f, 0xFF8FA3B5.toInt()).apply { setPadding(0, dp(4), 0, 0) }); root.addView(tv(dur(left * 60L), 18f, 0xFFF59E0B.toInt(), true)) }
        }
        if (age > 90 || err.isNotEmpty()) root.addView(tv(if (err.isNotEmpty()) err else "дані ${dur(age)} тому", 10f, 0xFFEF4444.toInt()))
        // розетки
        root.addView(tv("РОЗЕТКИ", 10f, 0xFF8FA3B5.toInt()).apply { setPadding(0, dp(12), 0, dp(4)) })
        val sa = j.optJSONArray("socks")
        if (sa != null) for (i in 0 until sa.length()) {
            val s = sa.getJSONObject(i); val st = s.optInt("s", -1); val id = s.getString("i")
            val cut = s.optBoolean("c")
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(6))
                background = box(if (st == 1) 0xFF123524.toInt() else 0xFF161B22.toInt(), null, 16) }
            row.addView(tv(s.getString("n"), 12f, Color.WHITE, true))
            val w = if (s.has("w")) " · ${s.getDouble("w").toInt()} Вт" else ""
            row.addView(tv(when (st) { 1 -> "увімкнено$w"; 0 -> "вимкнено"; else -> "немає зв'язку" }, 10f, if (st == 1) 0xFF2CE59B.toInt() else if (st < 0) 0xFFF59E0B.toInt() else 0xFF8FA3B5.toInt()))
            if (st >= 0) row.setOnClickListener { cmd(id, st != 1); row.alpha = 0.5f }
            root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(5)) })
        }
        val btn = tv("Вимкнути все важке", 12f, Color.WHITE, true).apply { background = box(0xFF7F1D1D.toInt(), null, 18); setPadding(dp(10), dp(10), dp(10), dp(10)); setOnClickListener { cmd("all", false); alpha = 0.5f } }
        root.addView(btn, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) })
    }
}
