package ua.home.gridguard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.webkit.WebView
import android.app.AlertDialog
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var db: Db
    private lateinit var body: FrameLayout
    private lateinit var tabsRow: LinearLayout
    private var tab = 0
    private var lastTouch = 0L
    private var tx = 0f; private var ty = 0f
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastTouch = System.currentTimeMillis()
        if (ev.action == android.view.MotionEvent.ACTION_DOWN) { tx = ev.rawX; ty = ev.rawY }
        else if (ev.action == android.view.MotionEvent.ACTION_UP) {
            val dx = ev.rawX - tx; val dy = ev.rawY - ty
            if (Math.abs(dx) > dp(90) && Math.abs(dx) > 2 * Math.abs(dy)) {
                val n = tabNames().size
                val ni = if (dx < 0) tab + 1 else tab - 1
                if (ni in 0 until n) { select(ni) }
            }
        }
        return super.dispatchTouchEvent(ev)
    }
    private var screen: ScrollView? = null
    private var viewMode = false

    // стан екрана «Відключення»
    private var showStats = false
    private lateinit var routerE: EditText; private lateinit var routerUE: EditText; private lateinit var routerPE: EditText
    private var sMode = 0
    private var chartSel = -1
    private var fMode = 1
    private var fPeriod = 3

    private val sockState = HashMap<String, Boolean?>()
    private var sockAt = 0L
    private var tuya: Tuya? = null
    private var viewerBusy = false
    private var viewerAt = 0L
    private var updAt = 0L
    private var lanFail = 0L
    private var ntfyAt = 0L

    private val BG = 0xFF0F1318.toInt(); private val CARD = 0xFF1A2027.toInt(); private val TILE = 0xFF232B33.toInt()
    private val SEC = 0xFF9AA5B1.toInt(); private val YEL = 0xFFEF9F27.toInt(); private val GRN = 0xFF63A02A.toInt()
    private val RED = 0xFFE24B4A.toInt(); private val BLU = 0xFF378ADD.toInt()
    private val periods = listOf("1 г", "3 г", "12 г", "Сьогодні", "Доба", "2 д", "3 д", "Тиждень", "Місяць", "Рік", "Все")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun now() = System.currentTimeMillis() / 1000
    private fun midnight(): Long {
        val c = Calendar.getInstance(); c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis / 1000
    }
    private fun periodFrom(i: Int): Long = when (i) {
        0 -> now() - 3600; 1 -> now() - 3 * 3600; 2 -> now() - 12 * 3600; 3 -> midnight(); 4 -> now() - 86400
        5 -> now() - 2 * 86400; 6 -> now() - 3 * 86400; 7 -> now() - 7 * 86400; 8 -> now() - 30 * 86400; 9 -> now() - 365 * 86400
        else -> 0L
    }
    private fun hm(ts: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(ts * 1000))
    private fun dur(sec: Long): String { val m = sec / 60; return if (m >= 60) "${m / 60} г ${m % 60} хв" else "$m хв" }
    private fun kwh(wh: Double) = "%.1f кВт·год".format(wh / 1000.0).replace('.', ',')
    private fun fx(v: Double, n: Int = 1) = "%.${n}f".format(v).replace('.', ',')

    // ---------- маленькі будівельні функції ----------
    private fun bg(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
    private fun tv(t: String, size: Float = 14f, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun card(title: String? = null, right: String? = null): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg(CARD, 14); setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(10)) }
        }
        if (title != null) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(tv(title, 12f, SEC), LinearLayout.LayoutParams(0, -2, 1f))
            if (right != null) r.addView(tv(right, 12f, SEC))
            c.addView(r)
        }
        return c
    }
    private fun tile(label: String, value: String, sub: String? = null, hi: Int? = null): LinearLayout {
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg(TILE, 10); setPadding(dp(10), dp(8), dp(10), dp(8))
            if (hi != null) background = GradientDrawable().apply { setColor(TILE); cornerRadius = dp(10).toFloat(); setStroke(dp(2), hi) }
        }
        t.addView(tv(label, 12f, SEC)); t.addView(tv(value, 19f, Color.WHITE, true))
        if (sub != null) t.addView(tv(sub, 12f, SEC))
        return t
    }
    private fun grid2(a: View, b: View): LinearLayout {
        val g = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, 0) } }
        g.addView(a, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, 0, dp(4), 0) })
        g.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), 0, 0, 0) })
        return g
    }
    private fun chip(t: String, sel: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 12f; setPadding(dp(10), dp(5), dp(10), dp(5))
        setTextColor(if (sel) 0xFF412402.toInt() else SEC); background = bg(if (sel) YEL else TILE, 20)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), dp(6)) }
    }
    private fun chipRow(vararg chips: View): LinearLayout {
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var row = LinearLayout(this); f.addView(row); var w = 0
        val max = resources.displayMetrics.widthPixels - dp(60)
        for (c in chips) {
            c.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val cw = c.measuredWidth + dp(6)
            if (w + cw > max) { row = LinearLayout(this); f.addView(row); w = 0 }
            row.addView(c); w += cw
        }
        return f
    }
    private fun line(l: String, r: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6))
        addView(tv(l, 14f), LinearLayout.LayoutParams(0, -2, 1f)); addView(tv(r, 14f, SEC))
    }

    // ---------- дані для головного екрана ----------
    private class V(val ts: Long, val ok: Boolean, val grid: Double, val batt: Double, val soc: Double, val p: Int, val lp: Int,
                    val left: Int, val outStart: Long, val gridA: Double)

    private fun cur(): V? {
        if (viewMode) {
            val r = Shared.remote ?: return null
            return V(r.ts, r.gridOk, r.grid, r.batt, r.soc, r.pLoad, r.loadPct, r.leftMin, r.outageStart, 0.0)
        }
        val l = Shared.live ?: return null
        val cap = Shared.capOf(prefs.getString("cap", "2500"))
        val soc = if (Shared.soc < 0) Shared.socFromV(l.batt) else Shared.soc
        return V(l.ts, Shared.gridOk != false && l.grid >= 150, l.grid, l.batt, soc, l.pLoad, l.loadPct,
            Shared.leftMinutes(soc, Shared.loadAvg, cap), Shared.outageStart, l.gridA)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        TuyaLocal.ctx = applicationContext
        prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val oldH = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            try { prefs.edit().putString("crash", e.toString() + " @ " + e.stackTrace.take(6).joinToString(" | ")).commit() } catch (_: Exception) {}
            oldH?.uncaughtException(th, e)
        }
        prefs.getString("crash", null)?.let { Shared.log("ЗБІЙ ПОПЕРЕДНЬОГО ЗАПУСКУ: $it"); prefs.edit().remove("crash").apply() }
        App.ctx = applicationContext; Journal.init(applicationContext)
        db = Db.get(this)
        if (!Shared.stationAllowed() && prefs.getString("mode", "hub") != "view") {
            prefs.edit().putString("mode", "view").putBoolean("run", false).apply()
            stopService(Intent(this, BridgeService::class.java))
        }
        viewMode = prefs.getString("mode", "hub") == "view"
        try { ClientPoll.schedule(applicationContext, viewMode) } catch (_: Throwable) {}
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(CARD) }
        root.addView(tabsRow, LinearLayout.LayoutParams(-1, dp(52)))
        setContentView(root)
        window.statusBarColor = BG
        buildTabs()
        select(0)
        val t = prefs.getString("tid", "")!!; val s = prefs.getString("tsec", "")!!
        if (t.isNotEmpty() && s.isNotEmpty()) tuya = Tuya(t, s)
        if (!viewMode) {
            prefs.edit().putBoolean("run", true).apply()
            ensureService()
            if (!Settings.canDrawOverlays(this) && !prefs.getBoolean("askedOverlay", false)) {
                prefs.edit().putBoolean("askedOverlay", true).apply()
                Toast.makeText(this, "Увімкніть «Поверх інших вікон» для GridGuard: тоді після оновлення він сам відкриється", Toast.LENGTH_LONG).show()
                try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
            }
            // один раз просимо не присипляти застосунок (система запам'ятовує)
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (!pm.isIgnoringBatteryOptimizations(packageName))
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {}
        }
    }

    private fun tabNames() = if (viewMode) listOf("Головна", "Відключення", "Розетки", "Налаштування") else listOf("Головна", "Відключення", "Розетки", "Налаштування")

    private fun buildTabs() {
        tabsRow.removeAllViews()
        tabNames().forEachIndexed { i, n ->
            tabsRow.addView(TextView(this).apply {
                text = n; gravity = Gravity.CENTER; textSize = 12f; maxLines = 1; setPadding(dp(2), 0, dp(2), 0)
                if (Build.VERSION.SDK_INT >= 26) setAutoSizeTextTypeUniformWithConfiguration(8, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setTextColor(if (i == tab) YEL else SEC); typeface = if (i == tab) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setOnClickListener { select(i) }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    private fun select(i: Int) { tab = i; buildTabs(); render(true) }

    private var askedInstall = false

    private fun tabKey(): String { val n = tabNames(); return n[tab.coerceIn(0, n.size - 1)] }

    override fun onResume() {
        super.onResume()
        h.removeCallbacksAndMessages(null)
        Schedule.refresh()
        try { WearSync.push(this, prefs.getString("topic", "") ?: "", Shared.hubIp.ifEmpty { prefs.getString("hubip", "") ?: "" }, Shared.tsIp.ifEmpty { prefs.getString("tsip", "") ?: "" }) } catch (_: Throwable) {}
        if (!viewMode && !Updater.canInstall(this) && !askedInstall) {
            askedInstall = true
            AlertDialog.Builder(this).setTitle("Дозвіл на оновлення")
                .setMessage("Щоб застосунок оновлювався сам, без підтверджень, один раз дозвольте йому встановлювати оновлення: увімкніть перемикач на наступному екрані.")
                .setPositiveButton("Дозволити") { _, _ -> startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                .setNegativeButton("Пізніше", null).show()
        }
        if (System.currentTimeMillis() - updAt > 900_000L) { updAt = System.currentTimeMillis(); thread { Updater.check(applicationContext, false) } }
        h.post(object : Runnable { override fun run() {
            if ((tabKey() == "Головна" || tabKey() == "Розетки") && System.currentTimeMillis() - lastTouch > 6000) render(false)
            h.postDelayed(this, if (tabKey() == "Розетки") 2000 else 5000) } })
    }

    override fun onPause() {
        h.removeCallbacksAndMessages(null)
        if (!viewMode) { val t = prefs.getString("tid", "")!!; val sc = prefs.getString("tsec", "")!!; tuya = if (t.isNotEmpty() && sc.isNotEmpty()) Tuya(t, sc) else null }
        super.onPause()
    }

    private fun render(force: Boolean) {
        val key = tabKey()
        if (key == "Налаштування" && !force && currentFocus is EditText) return
        if (!force && key == "Головна" && homeWeb?.isAttachedToWindow == true) {
            if (viewMode) pollViewer()
            val vv = cur()
            if (vv != null) { homeJson = homeJson(vv); if (homeReady) push(); return }
        }
        if (viewMode) pollViewer()
        if (key == "Відключення" || key == "Розетки") {
            val nm = if (key == "Відключення") "outages" else "power"
            if (!(pageName == nm && pageWeb?.isAttachedToWindow == true)) { body.removeAllViews(); body.addView(pageView(nm), FrameLayout.LayoutParams(-1, -1)); screen = null }
            else if (!force) pageWeb?.evaluateJavascript("if(window.tick)tick()", null)
            return
        }
        val sv = screen
        val keep = if (!force && sv != null) sv.scrollY else 0
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(16), dp(12), dp(16)) }
        when (key) {
            "Головна" -> home(col)
            "Відключення" -> outages(col)
            "Розетки" -> sockets(col)
            else -> settings(col)
        }
        val s = ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(-1, -2)); isFillViewport = false }
        body.removeAllViews(); body.addView(s, FrameLayout.LayoutParams(-1, -1))
        screen = s
        if (keep > 0) s.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener { override fun onPreDraw(): Boolean { s.viewTreeObserver.removeOnPreDrawListener(this); s.scrollTo(0, keep); return true } })
    }

    private fun openRouter() {
        var ip = prefs.getString("rtip", "")!!.trim()
        if (ip.isEmpty()) ip = Shared.routerGw
        if (ip.isEmpty()) { Toast.makeText(this, "Не знаю адресу роутера: впишіть її вручну (зазвичай 192.168.0.1)", Toast.LENGTH_LONG).show(); return }
        val base = if (ip.startsWith("http")) ip else "http://$ip"
        // головна "/" у TP-Link порожня — відкриваємо сторінку входу напряму
        val url = if (base.removePrefix("http://").removePrefix("https://").contains("/")) base else base.trimEnd('/') + "/webpages/login.html"
        val u = prefs.getString("rtuser", "")!!; val pw = prefs.getString("rtpass", "")!!
        val wv = WebView(this)
        wv.settings.javaScriptEnabled = true; wv.settings.domStorageEnabled = true
        wv.settings.useWideViewPort = true; wv.settings.loadWithOverviewMode = true
        wv.settings.setSupportZoom(true); wv.settings.builtInZoomControls = true; wv.settings.displayZoomControls = false
        val js = "(function(){var p=document.querySelector('input[type=password]');if(!p)return;var us=document.querySelectorAll('input[type=text],input[type=email],input:not([type])');var u=us.length?us[0]:null;" +
            "function set(e,v){var s=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;s.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}" +
            "if(u&&" + JSONObject.quote(u) + ".length)set(u," + JSONObject.quote(u) + ");if(" + JSONObject.quote(pw) + ".length)set(p," + JSONObject.quote(pw) + ")})()"
        wv.setBackgroundColor(Color.WHITE)
        val rhost = Uri.parse(url).host ?: ip
        wv.webViewClient = object : android.webkit.WebViewClient() {
            // роутер має власний самопідписаний сертифікат — пускаємо, але тільки для адреси самого роутера
            override fun onReceivedSslError(view: WebView?, handler: android.webkit.SslErrorHandler?, error: android.net.http.SslError?) {
                if (Uri.parse(error?.url ?: "").host == rhost) handler?.proceed() else handler?.cancel()
            }
            override fun onReceivedError(view: WebView?, req: android.webkit.WebResourceRequest?, err: android.webkit.WebResourceError?) {
                if (req?.isForMainFrame == true) view?.loadDataWithBaseURL(null, "<body style='font:16px sans-serif;padding:24px'><b>Роутер не відкрився</b><br><br>${err?.description}<br><br>Адреса: $url<br>Перевір, що телефон у Wi-Fi роутера й адреса вірна (Налаштування → Роутер).</body>", "text/html", "utf-8", null)
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                if (pw.isNotEmpty() || u.isNotEmpty()) { view?.evaluateJavascript(js, null); view?.postDelayed({ view.evaluateJavascript(js, null) }, 1500) }
            }
        }
        val lay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_NoActionBar).setView(lay).create()
        lay.addView(Button(this).apply { text = "✕ Закрити роутер"; setOnClickListener { dlg.dismiss() } })
        lay.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))
        dlg.show(); wv.loadUrl(url)
    }

    // ================= ГОЛОВНА =================
    // Екран зроблено як веб-сторінка (assets/home.html), щоб він збігався з макетом; дані підставляє програма.
    private val homeHist = ArrayList<Double>()
    private val invHist = ArrayList<Double>()
    private var homeWeb: WebView? = null
    private var homeReady = false
    private var homeJson = ""
    @Volatile private var remoteDh = "{}"

    inner class HomeBridge {
        @android.webkit.JavascriptInterface fun tab(i: Int) { h.post { select(i) } }
        @android.webkit.JavascriptInterface fun height(px: Int) { h.post { homeWeb?.let { w -> val lp = w.layoutParams; val hh = dp(px); if (lp != null && Math.abs(lp.height - hh) > 2) { lp.height = hh; w.layoutParams = lp } } } }
        @android.webkit.JavascriptInterface fun house(i: Int) { prefs.edit().putInt("house", i).apply() }
        @android.webkit.JavascriptInterface fun dh(): String = if (viewMode) remoteDh else Dehu.state().toString()
        @android.webkit.JavascriptInterface fun dhCmd(dp: String, raw: String) {
            if (viewMode) { sendCmd("dp|$dp|$raw", true); return }
            thread { val r = Dehu.cmd(dp, raw); h.post { if (r != "ok") Toast.makeText(this@MainActivity, r, Toast.LENGTH_LONG).show(); render(false) } }
        }
        @android.webkit.JavascriptInterface fun toggle(id: String, on: Boolean) { h.post { if (viewMode) sendCmd(id, on) else hubToggle(id, on) } }
    }

    private fun home(col: LinearLayout) {
        val v = cur()
        if (v == null) {
            col.addView(tv("Чекаю на дані…", 18f, Color.WHITE, true))
            col.addView(tv(if (viewMode) (Shared.remoteErr.ifEmpty { "Жду дані від сервера" }) else Shared.status, 13f, SEC))
            return
        }
        homeJson = homeJson(v)
        col.addView(webHome(), LinearLayout.LayoutParams(-1, dp(1500)))
    }

    /** Збирає всі дані головної в JSON. Виклик не чіпає жодних екранних елементів. */
    private fun homeJson(v: V): String {
        val age = now() - v.ts
        val sockSum = Shared.socks.sumOf { it.w ?: 0.0 }.toInt()
        val homeW = maxOf(v.p, sockSum)
        val chg = if (v.ok) Shared.chargeW else 0
        val cap = Shared.capOf(prefs.getString("cap", "2500"))
        val tar = if (viewMode) Shared.tariff else (prefs.getString("tar", "4.32")!!.replace(',', '.').toDoubleOrNull() ?: 4.32)
        homeHist.add(homeW.toDouble()); while (homeHist.size > 60) homeHist.removeAt(0)
        val alwaysW = Shared.socks.filter { !it.cut }.sumOf { it.w ?: 0.0 }
        val loadNow = if (v.ok) homeW + 40.0 else maxOf(v.p.toDouble(), homeW.toDouble())
        val loadLite = alwaysW + 40.0
        val o = JSONObject()
        o.put("ok", v.ok); o.put("upd", SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(v.ts * 1000))); o.put("stale", age > 30)
        o.put("gridV", v.grid.toInt()); o.put("chg", chg); o.put("soc", v.soc); o.put("cap", cap)
        o.put("battV", fx(v.batt)); o.put("home", homeW)
        o.put("outDur", if (!v.ok && v.outStart > 0) dur(now() - v.outStart) else "")
        o.put("house", prefs.getInt("house", 4))
        o.put("onDur", try { val le = db.events(0).lastOrNull(); if (v.ok && le != null && le[1] > 0) dur(now() - maxOf(le[1], Shared.okSince)) else if (v.ok && Shared.okSince > 0) dur(now() - Shared.okSince) else "" } catch (e: Throwable) { "" })
        o.put("homeNote", if (viewMode || Shared.live?.pLoad != 0) "поточне навантаження" else "оцінка за струмом мережі")
        invHist.add(homeW.toDouble() + chg); while (invHist.size > 60) invHist.removeAt(0)
        o.put("hist", org.json.JSONArray(homeHist)); o.put("ihist", org.json.JSONArray(invHist))
        o.put("load", loadNow.toInt()); o.put("autMin", Shared.leftMinutes(v.soc, loadNow, cap)); o.put("autLite", Shared.leftMinutes(v.soc, loadLite, cap)); o.put("liteW", if (alwaysW >= 60) loadLite.toInt() else 0)
        o.put("perH", (homeW + chg) / 1000.0 * tar); o.put("dayUah", Shared.dayUah); o.put("dayWh", Shared.dayWh); o.put("tar", tar)
        val cs = Shared.chSess
        if (cs != null && cs.t0 > 0 && ((cs.active && cs.wh > 5) || (now() - cs.t1 < 6 * 3600 && (cs.wh >= 50 || cs.s1 - cs.s0 >= 1)))) {
            o.put("cs", JSONObject().put("active", cs.active).put("time", hm(cs.t0) + (if (!cs.active) " – " + hm(cs.t1) else ""))
                .put("ds", cs.s1 - cs.s0).put("s0", cs.s0).put("s1", cs.s1).put("v0", cs.v0).put("v1", cs.v1).put("wh", cs.wh).put("uah", cs.uah)
                .put("dur", dur((if (cs.active) now() else cs.t1) - cs.t0)))
        }
        val last = db.events(now() - 7 * 86400).lastOrNull { it[1] > 0 }
        if (last != null) o.put("last", JSONObject().put("t", hm(last[0]) + " – " + hm(last[1])).put("d", dur(last[1] - last[0])))
        val nx = Schedule.next(System.currentTimeMillis())
        if (nx != null) {
            val n = System.currentTimeMillis()
            o.put("next", JSONObject().put("t", hm(nx[0] / 1000) + " – " + hm(nx[1] / 1000)).put("u", if (nx[0] <= n) "зараз за графіком" else "через " + dur((nx[0] - n) / 1000)))
        }
        if (nx != null) { val n2 = System.currentTimeMillis()
            o.put("phaseNext", if (v.ok) (if (nx[0] > n2) "відключення за графіком через " + dur((nx[0] - n2) / 1000) else "за графіком зараз відключення")
                else (if (nx[0] <= n2) "за графіком світло з'явиться через " + dur((nx[1] - n2) / 1000) else "за графіком світло буде через " + dur((nx[0] - n2) / 1000) + " і далі")) }
        val sa = org.json.JSONArray()
        for (d in Shared.socks) sa.put(JSONObject().put("id", d.id).put("name", d.name).put("cut", d.cut).put("on", if (d.on == null) JSONObject.NULL else d.on).put("w", d.w ?: 0.0).put("v", d.v ?: JSONObject.NULL).put("a", d.a ?: JSONObject.NULL))
        o.put("socks", sa)
        val warn = if (viewMode) (if (lanOk()) (if (age > 30) "Сервер не відповідає: ${dur(age)} тому" else null) else if (age > 1500) "Дані застарілі: ${dur(age)} тому" else "Через інтернет: оновлюється раз на 10 хв")
        else (if (age > 10) "Немає зв'язку з модулем (${dur(age)})" else null)
        o.put("warn", warn ?: "")
        val lvl = if (viewMode) Shared.loadLevel(v.p) else Shared.curLoadLevel
        o.put("lvl", lvl); o.put("lvlText", if (lvl > 0) Shared.loadText(lvl) + " (${v.p} Вт)" else "")
        return o.toString()
    }


    // ===== Вкладки «Відключення» і «Розетки» — веб-сторінки з даними через міст =====
    private var pageWeb: WebView? = null
    private var pageName = ""
    private fun tariffNow(): Double = if (viewMode) Shared.tariff else (prefs.getString("tar", "4.32")!!.replace(',', '.').toDoubleOrNull() ?: 4.32)

    inner class PageBridge {
        @android.webkit.JavascriptInterface fun clock(): Long = now()
        @android.webkit.JavascriptInterface fun cfg(): String = JSONObject().put("tar", tariffNow()).put("cap", Shared.capOf(prefs.getString("cap", "2500"))).toString()
        /** Відключення + фази «увімкнення/зарядка», від `from`. */
        /** Енергія по розетках (Вт·год) і виміряна зарядка за період — з хвилинних записів. */
        private fun skWh(a: Long, b: Long): Pair<JSONObject, Double> {
            val per = HashMap<String, Double>(); var chg = 0.0; var has = false
            for ((_, id, w) in try { db.skRows(a, b, 60) } catch (e: Throwable) { emptyList() }) {
                if (id == "_chg") { chg += w / 60.0; has = true } else if (id != "_inv") per[id] = (per[id] ?: 0.0) + w / 60.0
            }
            val o = JSONObject(); val names = Devices.list(this@MainActivity).associate { it.id to it.name }
            for ((id, wh) in per) if (wh >= 1.0) o.put(names[id] ?: id, Math.round(wh))
            return Pair(o, if (has) chg else -1.0)
        }
        @android.webkit.JavascriptInterface fun out(from: Long): String {
            val tar = tariffNow(); val cap = Shared.capOf(prefs.getString("cap", "2500"))
            val evs = db.events(from)
            val arr = org.json.JSONArray()
            for ((i, e) in evs.withIndex()) {
                val live = e[1] <= 0L; val end = if (live) now() else e[1]
                val rg = db.range(e[0], end)
                val mins = db.minutes(e[0], end)
                val o = JSONObject().put("s", e[0]).put("e", if (live) 0 else end).put("live", live)
                    .put("wh", rg.wh).put("avg", rg.avg).put("peak", rg.peak).put("peakTs", rg.peakTs).put("socA", rg.socA).put("socB", rg.socB)
                    .put("vA", if (mins.isNotEmpty()) mins.first()[1] else -1.0).put("vB", if (mins.isNotEmpty()) mins.last()[1] else -1.0)
                    .put("uah", rg.wh / 1000.0 * tar).put("sk", skWh(e[0], end).first)
                if (!live) {
                    val nextS = if (i + 1 < evs.size) evs[i + 1][0] else now()
                    val lim = minOf(nextS, end + 12 * 3600)
                    val ms = db.minutes(end, lim)
                    if (ms.size > 2) {
                        // зарядка триває, поки вольти/відсотки ростуть; кінець — коли досягли максимуму
                        val rows = db.series(end, lim)
                        var maxSoc = -1.0; var maxTs = end
                        for (r in rows) if (r.onGrid && r.soc > maxSoc + 0.4) { maxSoc = r.soc; maxTs = r.ts }
                        val cEnd = if (maxSoc >= 0) maxTs + 60 else end
                        val cm = db.minutes(end, maxOf(cEnd, end + 60))
                        val cr = db.range(end, maxOf(cEnd, end + 60))
                        val sA = if (cm.isNotEmpty()) db.range(end, end + 120).socA else -1.0
                        val sB = cr.socB
                        val est = if (sA >= 0 && sB >= sA) (sB - sA) / 100.0 * cap else 0.0
                        val skc = skWh(end, maxOf(cEnd, end + 60)); val chWh = if (skc.second >= 0) skc.second else est
                        o.put("ch", JSONObject().put("meas", skc.second >= 0).put("sk", skc.first).put("est", est).put("s", end).put("e", cEnd).put("wh", chWh).put("avg", cr.avg).put("peak", cr.peak).put("peakTs", cr.peakTs)
                            .put("socA", sA).put("socB", sB).put("vA", if (cm.isNotEmpty()) cm.first()[1] else -1.0).put("vB", if (cm.isNotEmpty()) cm.last()[1] else -1.0)
                            .put("uah", chWh / 1000.0 * tar))
                    }
                }
                arr.put(o)
            }
            val st = db.stats(from)
            val off = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L
            val days = org.json.JSONArray()
            for (d in db.byDay(from, off)) days.put(JSONObject().put("t", d.dayIdx * 86400 - off).put("min", d.battMin).put("wh", d.wh))
            return JSONObject().put("ev", arr).put("grid", st.totalWh - st.battWh).put("batt", st.battWh).put("battMin", st.battMin).put("days", days).toString()
        }
        /** Витрати: сьогодні / 7 днів / 30 днів (споживання дому за тарифом). */
        @android.webkit.JavascriptInterface fun cost(): String {
            val tar = tariffNow(); val n = now()
            val cal = java.util.Calendar.getInstance(); cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0)
            val a = org.json.JSONArray()
            for (f in longArrayOf(cal.timeInMillis / 1000, n - 7 * 86400, n - 30 * 86400)) {
                val wh = try { db.range(f, n).wh } catch (e: Throwable) { 0.0 }
                a.put(JSONObject().put("wh", wh).put("uah", wh / 1000.0 * tar))
            }
            return a.toString()
        }
        /** Стовпчики споживання: [ts, Вт, є мережа]. */
        @android.webkit.JavascriptInterface fun bars(from: Long, to: Long): String {
            val step = maxOf(60L, (to - from) / 240 / 60 * 60)
            val ms = db.minutes(from, to)
            val a = org.json.JSONArray()
            var bt = -1L; var sum = 0.0; var n = 0; var g = 1
            fun flush() { if (n > 0) a.put(org.json.JSONArray().put(bt).put(Math.round(sum / n)).put(g)) }
            for (m in ms) {
                val b = (m[0].toLong() / step) * step
                if (b != bt) { flush(); bt = b; sum = 0.0; n = 0; g = 1 }
                sum += m[2]; n++; if (m[3] < 1) g = 0
            }
            flush()
            return a.toString()
        }
        @android.webkit.JavascriptInterface fun live(): String {
            val l: PowerData.Series? = if (viewMode) viewLive else PowerData.live(this@MainActivity, 200)
            return if (l == null) "{}" else PowerData.toJson(l).toString()
        }
        @android.webkit.JavascriptInterface fun hist(from: Long, to: Long, step: Long): String {
            val r: PowerData.Series? = try {
                if (viewMode) { val j = hubGet("/hist?f=$from&t=$to&s=$step", 15000); if (j != null && j.has("t")) PowerData.fromJson(j) else null }
                else PowerData.hist(this@MainActivity, from, to, step)
            } catch (e: Throwable) { null }
            return if (r == null) "{}" else PowerData.toJson(r).toString()
        }
        @android.webkit.JavascriptInterface fun socks(): String {
            val a = org.json.JSONArray()
            for (d in Shared.socks) a.put(JSONObject().put("id", d.id).put("name", d.name).put("on", if (d.on == null) JSONObject.NULL else d.on).put("w", d.w ?: 0.0).put("v", d.v ?: JSONObject.NULL).put("a", d.a ?: JSONObject.NULL))
            val cg = cur()
            return JSONObject().put("socks", a).put("ok", cg?.ok ?: true).put("home", cg?.p ?: 0).toString()
        }
        @android.webkit.JavascriptInterface fun cutAll() { h.post { if (viewMode) sendCmd("all", false) else for (d in Devices.list(this@MainActivity).filter { it.cut }) hubToggle(d.id, false) } }
        @android.webkit.JavascriptInterface fun restoreSeq() { h.post {
            if (viewMode) sendCmd("seq", true) else { Devices.planRestore(this@MainActivity, 0); Toast.makeText(this@MainActivity, "Увімкну по одній: зараз, +5, +10, +15, +20 хв", Toast.LENGTH_LONG).show() } } }
    }

    private fun pageView(name: String): WebView {
        if (pageName != name) pageWeb = null
        val w = pageWeb ?: WebView(this).apply {
            setBackgroundColor(0xFF0B1218.toInt())
            settings.javaScriptEnabled = true; settings.allowFileAccess = true; settings.textZoom = 100
            isHorizontalScrollBarEnabled = false; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addJavascriptInterface(PageBridge(), "Android")
            loadUrl("file:///android_asset/$name.html")
        }.also { pageWeb = it; pageName = name }
        (w.parent as? ViewGroup)?.removeView(w)
        return w
    }

    private fun webHome(): WebView {
        val w = homeWeb ?: WebView(this).apply {
            setBackgroundColor(0xFF111723.toInt())
            settings.javaScriptEnabled = true
            settings.allowFileAccess = true
            isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            settings.setSupportZoom(false); settings.builtInZoomControls = false; settings.useWideViewPort = true; settings.loadWithOverviewMode = false; settings.textZoom = 100; setInitialScale(0)
            isLongClickable = false; setOnLongClickListener { true }
            addJavascriptInterface(HomeBridge(), "Android")
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) { homeReady = true; push() }
            }
            loadUrl("file:///android_asset/home.html")
        }.also { homeWeb = it }
        (w.parent as? ViewGroup)?.removeView(w)
        if (homeReady) push()
        return w
    }
    private fun push() { homeWeb?.evaluateJavascript("setData($homeJson)", null) }

    /** Уся статистика — в «Налаштування → Статистика», з головного екрана прибрана. */
    private fun statsCards(col: LinearLayout) {
        val s0 = midnight()
        val stt = db.stats(s0)
        val pk = db.range(s0, now())
        val tc = card("Сьогодні", "натисніть «Без світла»")
        val bl = tile("Без світла ›", dur(stt.battMin * 60L), "${stt.outages} відключ.", YEL).apply { setOnClickListener { fMode = 1; fPeriod = 3; select(1) } }
        tc.addView(grid2(tile("Спожито всього", kwh(stt.totalWh)), bl))
        tc.addView(grid2(tile("З батареї віддано", kwh(stt.battWh)), tile("Найбільше навантаження", "${pk.peak.toInt()} W", if (pk.peakTs > 0) "о " + hm(pk.peakTs) else null)))
        col.addView(tc)

        val gc = card("Графік", "12 годин")
        val cv = ChartView(this).apply { pts = db.series(now() - 12 * 3600, now()); from = now() - 12 * 3600; to = now() }
        gc.addView(cv, LinearLayout.LayoutParams(-1, dp(170)))
        gc.addView(tv("Помаранчеве — споживання від батареї, Вт  ·  синє — від мережі  ·  зелена лінія — заряд, %  ·  червоний фон — світла не було", 11f, SEC))
        col.addView(gc)

        val rec = db.records(s0)
        val hc = card("Здоров'я батареї", "сьогодні")
        hc.addView(grid2(tile("Найнижча напруга", if (rec.minV > 0) fx(rec.minV) + " V" else "—"), tile("Найвища напруга", if (rec.maxV > 0) fx(rec.maxV) + " V" else "—")))
        col.addView(hc)

        val all = db.records(0)
        val rc = card("Рекорди", "за весь час")
        rc.addView(line("Найдовше без світла", dur(all.longestOutage)))
        rc.addView(line("Найбільше навантаження", "${all.maxP.toInt()} W"))
        rc.addView(line("Найглибший розряд", if (all.minV > 0) fx(all.minV) + " V" else "—"))
        col.addView(rc)

        val jc = card("Журнал подій", "останні")
        val ev = db.events(now() - 7 * 86400).reversed().take(8)
        if (ev.isEmpty()) jc.addView(tv("Подій ще не було", 13f, SEC))
        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.US)
        for (e in ev) {
            if (e[1] > 0) jc.addView(line(fmt.format(Date(e[1] * 1000)) + " Світло повернулось", "було ${dur(e[1] - e[0])}"))
            jc.addView(line(fmt.format(Date(e[0] * 1000)) + " Світло зникло", ""))
        }
        col.addView(jc)
    }

    // ================= ВІДКЛЮЧЕННЯ =================
    private fun outages(col: LinearLayout) {
        val from = periodFrom(fPeriod); val to = now()
        val c = card(); c.addView(tv("Відключення", 18f, Color.WHITE, true))
        val modes = listOf("Все", "Тільки без світла", "Тільки зі світлом")
        c.addView(chipRow(*modes.mapIndexed { i, n -> chip(n, fMode == i) { fMode = i; render(false) } }.toTypedArray()))
        c.addView(chipRow(*periods.mapIndexed { i, n -> chip(n, fPeriod == i) { fPeriod = i; render(false) } }.toTypedArray()))
        col.addView(c)

        val gc = card("Споживання по хвилинах", "Вт")
        val series = db.series(from, to)
        val f = if (from <= 0 && series.isNotEmpty()) series[0].ts else from
        val cv = ChartView(this).apply { pts = series; mode = fMode; this.from = f; this.to = to }
        gc.addView(cv, LinearLayout.LayoutParams(-1, dp(230)))
        gc.addView(tv("Помаранчеве — без світла (з батареї) · синє — зі світлом (з мережі) · зелена лінія — заряд, % · червоний фон — відключення", 11f, SEC))
        col.addView(gc)

        val evs = db.events(from)
        var n = 0
        for (e in evs) {
            n++
            val end = if (e[1] > 0) e[1] else now()
            val rg = db.range(e[0], end)
            val cc = card("$n-ше відключення", "${hm(e[0])} – ${if (e[1] > 0) hm(e[1]) else "іде"} · ${dur(end - e[0])}")
            cc.addView(grid2(tile("Спожито", kwh(rg.wh)), tile("Середнє", "${rg.avg.toInt()} W")))
            cc.addView(grid2(tile("Пік", "${rg.peak.toInt()} W", if (rg.peakTs > 0) "о " + hm(rg.peakTs) else null),
                tile("Заряд батареї", if (rg.socA >= 0) "${rg.socA.toInt()}% → ${rg.socB.toInt()}%" else "—")))
            col.addView(cc)
        }
        if (evs.isEmpty()) col.addView(card().apply { addView(tv("За цей період відключень не було", 14f, SEC)) })

        val st = db.stats(from)
        val gc2 = card("Коли світло є", "за період")
        gc2.addView(grid2(tile("Спожито з мережі", kwh(st.totalWh - st.battWh)), tile("Від батареї", kwh(st.battWh), dur(st.battMin * 60L))))
        col.addView(gc2)

        val off = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L
        val days = db.byDay(from, off)
        val dc = card("За днями", "без світла / спожито")
        if (days.isEmpty()) dc.addView(tv("Даних ще немає", 13f, SEC))
        val df = SimpleDateFormat("dd.MM", Locale.US)
        for (d in days) dc.addView(line(df.format(Date((d.dayIdx * 86400 - off) * 1000)), "${dur(d.battMin * 60L)} · ${kwh(d.wh)}"))
        col.addView(dc)
    }

    // ================= РОЗЕТКИ =================
    private fun sockets(col: LinearLayout) { socketsView(col) }

    private val PCOL = intArrayOf(0xFFEF9F27.toInt(), 0xFF378ADD.toInt(), 0xFF63A02A.toInt(), 0xFFE24B4A.toInt(), 0xFFB07CE8.toInt(), 0xFF2FC4B2.toInt(), 0xFFE67E22.toInt(), 0xFFD96EA5.toInt())
    private val pPeriods = listOf("1 г" to 0, "3 г" to 1, "Сьогодні" to 3, "Доба" to 4, "Тиждень" to 7, "Місяць" to 8)
    private var pPeriod = 2
    private var viewLive: PowerData.Series? = null
    private var histS: PowerData.Series? = null
    private var histKey = ""
    private var histAt = 0L
    private var histBusy = false

    private fun sub(s: PowerData.Series): PowerData.Series {
        val k = chartSel
        if (k < 0 || k >= s.w.size) return s
        return PowerData.Series(listOf(s.ids[k]), listOf(s.names[k]), s.t, arrayOf(s.w[k]), DoubleArray(s.t.size), s.inv)
    }
    private fun cols(s: PowerData.Series): IntArray = if (chartSel in 0 until s.w.size) intArrayOf(PCOL[chartSel % PCOL.size]) else PCOL

    private fun legendRow(color: Int, name: String, value: String): LinearLayout {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
        r.addView(View(this).apply { background = bg(color, 3) }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { setMargins(0, 0, dp(8), 0) })
        r.addView(tv(name, 13f), LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(tv(value, 13f, SEC))
        return r
    }

    private fun powerCards(col: LinearLayout) {
        val live: PowerData.Series? = if (viewMode) viewLive else PowerData.live(this, 200)
        val c = card("Споживання онлайн", "останні 10 хв")
        if (live != null && live.names.isNotEmpty()) {
            val chs = ArrayList<View>()
            chs.add(chip("Усі разом", chartSel < 0) { chartSel = -1; histKey = ""; render(true) })
            for (j in live.names.indices) chs.add(chip(live.names[j].substringBefore(" +").take(12), chartSel == j) { chartSel = j; histKey = ""; render(true) })
            c.addView(chipRow(*chs.toTypedArray()))
        }
        if (live == null || live.t.size < 2) {
            c.addView(tv(if (viewMode) "Онлайн-графік працює вдома по Wi-Fi або через Tailscale" else "Збираю дані з розеток…", 13f, SEC))
        } else {
            val n = live.t.size; val k = live.w.size
            var sum = 0.0
            for (j in 0 until k) sum += live.w[j][n - 1]
            val chg = live.chg[n - 1]; val inv = live.inv[n - 1]
            val gridOn = cur()?.ok != false
            c.addView(tv(if (gridOn) "Дім по розетках: ${sum.toInt()} Вт" else "Дім по розетках: ${sum.toInt()} Вт · інвертор: ${inv.toInt()} Вт", 16f, Color.WHITE, true))
            if (gridOn && chg > 0) c.addView(tv("Зарядка батарей: ${chg.toInt()} Вт · з мережі разом ≈ ${(sum + chg).toInt()} Вт", 12f, SEC))
            c.addView(PowerChart(this).apply { s = sub(live); colors = cols(live) }, LinearLayout.LayoutParams(-1, dp(190)))
            for (j in 0 until k) c.addView(legendRow(PCOL[j % PCOL.size], live.names[j], "${live.w[j][n - 1].toInt()} Вт"))
            if (chg > 0) c.addView(legendRow(0xFF6B7683.toInt(), "Зарядка батарей", "${chg.toInt()} Вт"))
        }
        col.addView(c)

        val hc = card("Історія споживання")
        hc.addView(chipRow(*pPeriods.mapIndexed { i, p -> chip(p.first, i == pPeriod) { pPeriod = i; histKey = ""; render(true) } }.toTypedArray()))
        val from = periodFrom(pPeriods[pPeriod].second); val to = now()
        val step = maxOf(60L, (to - from) / 300 / 60 * 60)
        val key = "$pPeriod"
        if ((histKey != key || System.currentTimeMillis() - histAt > 30000) && !histBusy) {
            histBusy = true; histKey = key; histAt = System.currentTimeMillis()
            thread {
                val r: PowerData.Series? = try {
                    if (viewMode) { val j = hubGet("/hist?f=$from&t=$to&s=$step", 15000); if (j != null && j.has("t")) PowerData.fromJson(j) else null }
                    else PowerData.hist(this, from, to, step)
                } catch (e: Throwable) { null }
                h.post { histS = r; histBusy = false; if (tabKey() == "Розетки") render(false) }
            }
        }
        val hs = histS
        if (hs == null || hs.t.size < 2) {
            hc.addView(tv(if (histBusy) "Завантажую…" else if (viewMode) "Історія доступна вдома по Wi-Fi або через Tailscale" else "Історія ще збирається (запис іде щохвилини)", 13f, SEC))
        } else {
            hc.addView(PowerChart(this).apply { s = sub(hs); colors = cols(hs) }, LinearLayout.LayoutParams(-1, dp(190)))
            var total = 0.0
            for (j in hs.w.indices) {
                var wh = 0.0
                for (i in 0 until hs.t.size - 1) wh += hs.w[j][i] * (hs.t[i + 1] - hs.t[i]) / 3600.0
                total += wh
                hc.addView(legendRow(PCOL[j % PCOL.size], hs.names[j], kwh(wh)))
            }
            hc.addView(tv("Разом по розетках: " + kwh(total), 13f, Color.WHITE, true).apply { setPadding(0, dp(6), 0, 0) })
        }
        col.addView(hc)
    }

    private fun hubToggle(id: String, on: Boolean) {
        thread {
            if (id == Dehu.ID) Dehu.mark(on)
            val t = tuya
            val err = try { if (t != null) t.setSwitch(id, on) else if (TuyaLocal.setSwitch(id, on)) null else "розетка не відповідає по Wi-Fi" } catch (e: Throwable) { "виняток " + e }
            if (err != null) { Shared.log("Розетка: $err"); h.post { Toast.makeText(this, "Помилка: $err", Toast.LENGTH_LONG).show() } }
            h.post { render(false) }
        }
    }

    private fun lanOk() = viewMode && (Shared.hubIp.isNotEmpty() || Shared.tsIp.isNotEmpty()) && System.currentTimeMillis() - lanFail > 60000

    private fun socketsView(col: LinearLayout) {
        val c = card("Розетки", if (!viewMode) "наживо, по Wi-Fi вдома" else if (!lanOk()) "через інтернет" else if (Shared.viaTs) "Tailscale" else "наживо, по Wi-Fi вдома")
        val ss = Shared.socks
        if (ss.isEmpty()) { c.addView(tv(if (viewMode) Shared.remoteErr.ifEmpty { "Чекаю дані від сервера…" } else "Чекаю дані розеток (потрібні ключі Tuya і запущена сервер)", 13f, SEC)); col.addView(c); powerCards(col); return }
        if (Shared.wifiInfo.isNotEmpty()) c.addView(tv(Shared.wifiInfo, 11f, if (Shared.wifiInfo.contains("НЕ відповідає")) RED else SEC).apply { setPadding(0, dp(2), 0, dp(4)) })
        val modes = listOf("Вт", "В", "А", "кВт·год")
        c.addView(chipRow(*modes.mapIndexed { i, n -> chip(n, i == sMode) { sMode = i; render(true) } }.toTypedArray()))
        val homeSum = ss.sumOf { it.w ?: 0.0 }
        val cg = cur()
        c.addView(tv("Разом по розетках: ${homeSum.toInt()} Вт" + (if (cg != null && cg.ok && Shared.chargeW > 50) " · зарядка станції ${Shared.chargeW} Вт" else ""), 14f, Color.WHITE, true).apply { setPadding(0, dp(6), 0, dp(4)) })
        for (d in ss) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(tv(d.name, 15f))
            names.addView(tv(when (d.on) { true -> "увімкнено"; false -> "вимкнено"; null -> "зв'язку нема" }, 12f, if (d.on == true) GRN else if (d.on == null) RED else SEC))
            row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
            val big = when (sMode) {
                0 -> d.w?.let { "${it.toInt()} Вт" }
                1 -> d.v?.let { fx(it) + " В" }
                2 -> d.a?.let { fx(it, 2) + " А" }
                else -> d.k?.let { fx(it, 2) + " кВт·год" }
            }
            val shown = if (sMode == 0 && d.on == false) "0 Вт" else if (sMode == 2 && d.on == false) "0,00 А" else (big ?: "—")
            row.addView(tv(shown, 17f, if (d.on == true) Color.WHITE else SEC, true).apply { setPadding(0, 0, dp(12), 0) })
            row.addView(Switch(this).apply { isChecked = d.on == true; setOnClickListener { if (viewMode) sendCmd(d.id, isChecked) else hubToggle(d.id, isChecked) } })
            c.addView(row)
        }
        col.addView(c)
        powerCards(col)
        val bc = card()
        bc.addView(Button(this).apply {
            text = "Вимкнути все важке"
            setOnClickListener { if (viewMode) sendCmd("all", false) else for (d in Devices.list(this@MainActivity).filter { it.cut }) hubToggle(d.id, false) }
        })
        bc.addView(Button(this).apply {
            text = "Увімкнути важке по черзі (кожні 5 хв)"
            setOnClickListener {
                if (viewMode) sendCmd("seq", true)
                else { Devices.planRestore(this@MainActivity, 0); Toast.makeText(this@MainActivity, "Увімкну по одній: зараз, +5, +10, +15, +20 хв", Toast.LENGTH_LONG).show() }
            }
        })
        if (viewMode && !lanOk()) bc.addView(tv("Поза домом команда йде через інтернет — виконується за 5–15 секунд.", 12f, SEC))
        col.addView(bc)
    }

    // ================= НАЛАШТУВАННЯ =================

    private fun field(col: LinearLayout, label: String, value: String, pass: Boolean = false): EditText {
        col.addView(tv(label, 12f, SEC).apply { setPadding(0, dp(10), 0, 0) })
        val e = EditText(this).apply {
            setText(value); setTextColor(Color.WHITE); textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or (if (pass) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
        }
        col.addView(e); return e
    }

    private var cfgOpen = false

    /** Поле, що саме зберігається при кожній зміні (кнопки «Зберегти» більше немає). */
    private fun sfield(col: LinearLayout, label: String, key: String, def: String, pass: Boolean = false, shown: String = def): EditText {
        val e = field(col, label, shown, pass)
        e.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(x: android.text.Editable?) { prefs.edit().putString(key, x.toString().trim()).apply() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        return e
    }



    /** Кладе файл у «Завантаження» (без дозволів, Android 10+). */
    private fun saveDl(name: String, mime: String, data: ByteArray) {
        val v = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name); put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
        }
        val u = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("немає доступу")
        contentResolver.openOutputStream(u)?.use { it.write(data) }
    }

    private fun journalCard(col: LinearLayout) {
        val c = card("Журнал і зв'язок розеток", "за 24 години")
        if (viewMode) { c.addView(tv("Журнал веде телефон-сервер.", 12f, SEC)); col.addView(c); return }
        for (l in Journal.summary(24)) c.addView(tv(l, 13f, if (l.contains("на зв'язку 100%") || l.contains("даних немає")) SEC else Color.WHITE).apply { setPadding(0, dp(2), 0, dp(2)) })
        c.addView(Button(this).apply {
            text = "Відправити журнал Claude"
            setOnClickListener {
                isEnabled = false; text = "Відправляю…"
                val topic = prefs.getString("logtopic", null) ?: ("gg-" + java.util.UUID.randomUUID().toString().replace("-", "").take(14)).also { prefs.edit().putString("logtopic", it).apply() }
                thread {
                    val body = Journal.dump(24)
                    val stamp = System.currentTimeMillis() / 1000
                    // одне повідомлення (ntfy сам зробить вкладення): раніше було до 25 штук і вичерпувало добовий ліміт
                    var err: String? = Net.publish(topic, body.take(120_000), "log $stamp 1/2")
                    if (err == null) { val gz = Telemetry.gz(24); if (gz != null) err = Net.publishBytes(topic, gz, "tel $stamp 2/2", "tel-$stamp.csv.gz") else Net.publish(topic, "телеметрії ще нема", "tel $stamp 2/2") }
                    var saved = ""
                    if (err != null) saved = try {
                        saveDl("gridguard-журнал-$stamp.txt", "text/plain", body.toByteArray())
                        val gz2 = Telemetry.gz(24); if (gz2 != null) saveDl("gridguard-тел-$stamp.csv.gz", "application/gzip", gz2)
                        " Збережено у «Завантаження»: gridguard-журнал-$stamp.txt" + (if (gz2 != null) " і gridguard-тел-$stamp.csv.gz" else "") + " — прикріпіть їх у чат Claude."
                    } catch (e: Throwable) { "" }
                    h.post {
                        if (saved.isNotEmpty()) AlertDialog.Builder(this@MainActivity).setTitle("ntfy не прийняв").setMessage("$err\n\n" + saved.trim()).setPositiveButton("OK", null).show()
                        isEnabled = true; text = "Відправити журнал Claude"
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("log", "ntfy-тема журналу: $topic ($stamp)"))
                        Toast.makeText(this@MainActivity, if (err == null) "Відправлено. Напишіть Claude в чаті: «журнал»" else "Не вдалось: $err", Toast.LENGTH_LONG).show()
                        if (err == null) AlertDialog.Builder(this@MainActivity).setTitle("Журнал відправлено").setMessage("Напишіть Claude слово «журнал». Якщо це перший раз, вставте у чат скопійований рядок (там назва теми, це не пароль).").setPositiveButton("Ок", null).show()
                    }
                }
            }
        })
        col.addView(c)
    }

    private var timersOpen = false
    private fun timersCard(col: LinearLayout) {
        val c = card()
        c.addView(tv((if (timersOpen) "▾ " else "▸ ") + "Таймери по розетках", 16f, Color.WHITE, true).apply { setOnClickListener { timersOpen = !timersOpen; render(true) } })
        if (!timersOpen) { col.addView(c); return }
        val plan = prefs.getString("plan", "B")
        c.addView(tv("План розеток:", 12f, SEC).apply { setPadding(0, dp(8), 0, dp(2)) })
        c.addView(chipRow(
            chip("А · завжди в мережі", plan == "A") { prefs.edit().putString("plan", "A").apply(); render(true) },
            chip("Б · за графіком", plan == "B") { prefs.edit().putString("plan", "B").apply(); render(true) }))
        c.addView(tv(if (plan == "A") "План А: розетки увімкнені завжди, вимикаються лише коли світло зникло, вмикаються по черзі після повернення."
            else "План Б: за графіком ДТЕК розетки вимикаються за 5 хв до відключення й вмикаються по черзі після нього.", 12f, SEC).apply { setPadding(0, dp(4), 0, dp(6)) })
        c.addView(tv("Таймери стоять у самих розетках — працюють, навіть якщо телефон пішов і Bluetooth відключився (до 24 год вперед):", 12f, SEC).apply { setPadding(0, 0, 0, dp(4)) })
        val nx = Schedule.next(System.currentTimeMillis())
        if (nx != null) c.addView(tv("Найближче відключення: ${hm(nx[0] / 1000)} – ${hm(nx[1] / 1000)}", 13f, Color.WHITE, true).apply { setPadding(0, 0, 0, dp(4)) })
        val df = SimpleDateFormat("HH:mm", Locale.US)
        if (viewMode) c.addView(tv("Стан таймерів видно на телефоні-сервері.", 12f, SEC))
        else for (d in Devices.list(this).filter { it.cut }) {
            val t = Shared.timers[d.id]
            val txt = if (t != null && t.first > System.currentTimeMillis()) (if (t.second) "вимкнеться о " else "увімкнеться о ") + df.format(Date(t.first)) else "таймера нема"
            c.addView(line(d.name, txt))
        }
        col.addView(c)
    }

    private fun settings(col: LinearLayout) {
        val top = card()
        fun btn(t: String, f: () -> Unit) = top.addView(Button(this).apply { text = t; setOnClickListener { f() } })
        // Оновлення: само перевіряється й ставиться; кнопка лише коли є нова версія
        top.addView(tv("Версія ${Updater.version(this)}" + (if (Updater.info.isNotEmpty()) " · " + Updater.info else ""), 12f, SEC))
        if (!Updater.canInstall(this)) btn("Дозволити автооновлення") {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        } else if (Updater.available > Updater.version(this)) btn("Оновити до v${Updater.available}") {
            thread { Updater.check(applicationContext, true); h.post { render(true) } }
        } else btn("Перевірити оновлення") {
            thread { Updater.check(applicationContext, true); h.post { render(true) } }
        }
        if (viewMode) btn("Оновити сервер") { updateStationDialog() }
        if (viewMode) btn("Показати лог сервера") {
            thread {
                val j = hubGet("/log", 6000)
                h.post {
                    val tv = TextView(this); tv.textSize = 11f; tv.setPadding(24, 16, 24, 16); tv.setTextIsSelectable(true)
                    tv.text = j?.optString("log") ?: "Сервер не відповідає напряму (потрібна версія сервера 25+ і Wi-Fi/Tailscale)"
                    val sv = ScrollView(this); sv.addView(tv)
                    AlertDialog.Builder(this).setTitle("Лог сервера").setView(sv).setPositiveButton("Закрити", null).show()
                }
            }
        }
        if (!viewMode) btn("Перевірити розетки (Tuya)") { checkTuya() }
        col.addView(top)
        timersCard(col)
        journalCard(col)

        // Журнал: маленьке вікно, гортається пальцем
        val lc = card("Журнал (гортайте)")
        lc.addView(tv(Shared.status, 13f, Color.WHITE))
        val lsv = object : ScrollView(this) {
            override fun onTouchEvent(ev: android.view.MotionEvent): Boolean { parent?.requestDisallowInterceptTouchEvent(true); return super.onTouchEvent(ev) }
            override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean { parent?.requestDisallowInterceptTouchEvent(true); return super.onInterceptTouchEvent(ev) }
        }
        lsv.addView(TextView(this).apply { text = Shared.logText(); textSize = 11f; setTextColor(SEC) })
        lc.addView(lsv, LinearLayout.LayoutParams(-1, dp(200)))
        col.addView(lc)

        // Налаштування: згортаються одним дотиком
        val hc = card()
        hc.addView(Button(this).apply { text = (if (cfgOpen) "▾ " else "▸ ") + "Налаштування"; setOnClickListener { cfgOpen = !cfgOpen; render(true) } })
        col.addView(hc)
        if (cfgOpen) {
            val c = card()
            if (!viewMode) {
                sfield(c, "Tuya Access ID", "tid", "", false, prefs.getString("tid", "")!!)
                sfield(c, "Tuya Access Secret", "tsec", "", true, prefs.getString("tsec", "")!!)
                sfield(c, "Bluetooth-адреса модуля", "mac", "", false, prefs.getString("mac", "E8:88:6C:53:13:21")!!)
                sfield(c, "Корисна ємність батарей, Вт·год", "cap", "", false, Shared.capOf(prefs.getString("cap", "2500")).toInt().toString())
                sfield(c, "Тариф, грн/кВт·год", "tar", "", false, prefs.getString("tar", "4.32")!!)
                sfield(c, "Нічний тариф 23:00–07:00 (порожньо — як денний)", "tarn", "", false, prefs.getString("tarn", "")!!)
                c.addView(CheckBox(this).apply { text = "Вимикати розетки, коли зникає світло"; setTextColor(Color.WHITE); isChecked = prefs.getBoolean("autocut", true)
                    setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("autocut", on).apply() } })
            }
            sfield(c, if (viewMode) "Код сервера (скопіюйте з телефону сервера)" else "Код для дружини", "topic", "", false, prefs.getString("topic", "") ?: "")
            if (viewMode) {
                val tsE = field(c, "Адреса сервера в Tailscale (100.x.x.x) — необов'язково", prefs.getString("tsip", "") ?: "")
                tsE.addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(e: android.text.Editable?) { val v = e.toString().trim(); prefs.edit().putString("tsip", v).apply(); Shared.tsIp = v }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            }
            c.addView(Button(this).apply { text = "Експорт налаштувань та історії"; setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"; putExtra(Intent.EXTRA_TITLE, "gridguard-backup.json") }, 101) } })
            c.addView(Button(this).apply { text = "Імпорт налаштувань та історії"; setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, 102) } })
            col.addView(c)
            if (!viewMode) {
                val rc = card("Роутер (для сервера)")
                val gw = Shared.routerGw
                routerE = field(rc, "Адреса роутера (порожньо — шлюз ${if (gw.isEmpty()) "Wi-Fi" else gw})", prefs.getString("rtip", "")!!)
                routerUE = field(rc, "Логін роутера", prefs.getString("rtuser", "")!!)
                routerPE = field(rc, "Пароль роутера", prefs.getString("rtpass", "")!!, true)
                rc.addView(Button(this).apply { text = "Відкрити роутер"; setOnClickListener {
                    prefs.edit().putString("rtip", routerE.text.toString().trim()).putString("rtuser", routerUE.text.toString().trim()).putString("rtpass", routerPE.text.toString()).apply()
                    openRouter() } })
                col.addView(rc)
            }
        }
        val sb = card()
        sb.addView(Button(this).apply { text = if (showStats) "Сховати статистику" else "Статистика (графік, рекорди, журнал)"; setOnClickListener { showStats = !showStats; render(true) } })
        col.addView(sb)
        if (showStats) statsCards(col)
    }

    private fun ensureService() {
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1) else startForegroundService(Intent(this, BridgeService::class.java))
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (!viewMode) startForegroundService(Intent(this, BridgeService::class.java))
    }

    private fun checkTuya() {
        val t = Tuya(prefs.getString("tid", "")!!.trim(), prefs.getString("tsec", "")!!.trim())
        Shared.log("Перевіряю Tuya…")
        thread {
            val r = t.check()
            for (x in r.split("\n")) Shared.log(x)
            Shared.log("Шукаю розетки в Wi-Fi…")
            val dl = TuyaLocal.discover(true)
            for (x in dl.split("\n")) Shared.log(x)
            h.post { render(false); AlertDialog.Builder(this).setTitle("Перевірка розеток").setMessage(r + "\n\n" + dl).setPositiveButton("Ок", null).show() }
        }
    }

    // ================= ПЕРЕГЛЯД (дружина) =================


    private fun hubGet(path: String, readMs: Int): JSONObject? {
        if (Shared.hubIp.isEmpty()) Shared.hubIp = prefs.getString("hubip", "") ?: ""
        if (Shared.tsIp.isEmpty()) Shared.tsIp = prefs.getString("tsip", "") ?: ""
        val tp = prefs.getString("topic", "") ?: ""
        val order = if (Shared.viaTs) listOf(true, false) else listOf(false, true)
        for (ts in order) {
            val ip = if (ts) Shared.tsIp else Shared.hubIp
            if (ip.isEmpty()) continue
            try {
                val c = URL("http://$ip:8787$path" + (if (path.contains('?')) "&" else "?") + "k=" + URLEncoder.encode(tp, "UTF-8")).openConnection() as HttpURLConnection
                c.connectTimeout = 1500; c.readTimeout = readMs
                if (c.responseCode == 200) { val j = JSONObject(c.inputStream.bufferedReader().readText()); Shared.viaTs = ts; return j }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun updateStationDialog() {
        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(48, 32, 48, 16)
        val tvS = TextView(this); tvS.textSize = 15f; tvS.text = "З'єднуюсь із сервером…"
        val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); pb.isIndeterminate = true; pb.max = 100
        val tvV = TextView(this); tvV.textSize = 12f; tvV.setPadding(0, 16, 0, 0)
        col.addView(tvS); col.addView(pb); col.addView(tvV)
        val dlg = AlertDialog.Builder(this).setTitle("Оновлення сервера").setView(col).setPositiveButton("Закрити", null).create()
        var alive = true
        dlg.setOnDismissListener { alive = false }
        dlg.show()
        fun ui(text: String, pct: Int, v: String = "", done: Boolean = false) = h.post {
            tvS.text = text; tvV.text = v
            if (pct < 0) pb.isIndeterminate = true else { pb.isIndeterminate = false; pb.progress = pct }
            if (done) { pb.isIndeterminate = false; pb.progress = 100 }
        }
        thread {
            val first = hubGet("/s", 4000)
            if (first == null || !first.has("ver")) { ui("Сервер не відповідає напряму (потрібна версія сервера 25+ і Wi-Fi/Tailscale)", 0); return@thread }
            val v0 = first.optLong("ver")
            hubGet("/c?id=upd&on=1", 8000)
            val t0 = System.currentTimeMillis()
            var seenWork = false; var misses = 0
            while (alive && System.currentTimeMillis() - t0 < 5 * 60_000L) {
                Thread.sleep(1500)
                val j = hubGet("/s", 2500)
                if (j == null) {
                    misses++
                    if (misses >= 2) ui("Сервер перезапускається…", -1, "було v$v0")
                    continue
                }
                misses = 0
                val v = j.optLong("ver", v0)
                val st = j.optString("us", ""); val up = j.optInt("up", -1)
                if (v > v0) { ui("✅ Сервер оновлено до v$v", 100, "було v$v0, тепер v$v", true); return@thread }
                if (st == "Остання версія") { ui("Сервер вже має останню версію v$v", 100, "оновлення не потрібне", true); return@thread }
                if (st.startsWith("Помилка")) { ui(st, 0, "v$v"); return@thread }
                if (st.isNotEmpty()) seenWork = true
                ui(if (st.isEmpty()) "Чекаю відповіді сервера…" else st, up, "зараз v$v" + (if (up >= 0) " · $up%" else ""))
            }
            if (alive) ui("Не дочекався завершення. Подивись «Показати лог сервера»", 0)
        }
    }

    private fun sendCmd(id: String, on: Boolean) {
        thread {
            val j = hubGet("/c?id=" + URLEncoder.encode(id, "UTF-8") + "&on=" + (if (on) 1 else 0), 10000)
            if (j != null && j.has("t")) {
                parseRemote(j); 
                val r = j.optString("r", "ok")
                if (r != "ok") h.post { Toast.makeText(this, r, Toast.LENGTH_LONG).show() }
            } else {
                lanFail = System.currentTimeMillis()
                val tp = prefs.getString("topic", "") ?: ""
                val err = Net.publish("$tp-cmd", JSONObject().put("id", id).put("on", on).toString())
                h.post { Toast.makeText(this, err ?: "Команду надіслано через інтернет", Toast.LENGTH_SHORT).show() }
                try { Thread.sleep(6000) } catch (_: Exception) {}
                viewerAt = 0
            }
            h.post { render(false) }
        }
    }

    private fun parseRemote(last: JSONObject) {
        remoteDh = last.optJSONObject("dh")?.toString() ?: "{}"
        Shared.okSince = last.optLong("ok0", 0)
        try { ClientPoll.onData(applicationContext, last) } catch (_: Throwable) {}
        Shared.remote = Shared.Remote(last.getLong("t"), last.getDouble("g"), last.getDouble("b"), last.getDouble("soc"), last.getInt("p"),
            last.getInt("left"), last.getBoolean("ok"), last.optLong("o", 0), last.optInt("lp", 0))
        val ip = last.optString("ip", "")
        if (ip.isNotEmpty()) { Shared.hubIp = ip; prefs.edit().putString("hubip", ip).apply() }
        val tip = last.optString("tip", "")
        if (tip.isNotEmpty()) { Shared.tsIp = tip; prefs.edit().putString("tsip", tip).apply() }
        val sa = last.optJSONArray("socks")
        if (sa != null) {
            val l = ArrayList<Shared.Sock>()
            for (i in 0 until sa.length()) {
                val o = sa.getJSONObject(i)
                val st = o.optInt("s", -1)
                l.add(Shared.Sock(o.getString("i"), o.getString("n"), if (st < 0) null else st == 1, if (o.has("w")) o.getDouble("w") else null, o.optBoolean("c"), if (o.has("v")) o.getDouble("v") else null, if (o.has("a")) o.getDouble("a") else null, if (o.has("k")) o.getDouble("k") else null))
            }
            Shared.socks = l; Shared.socksAt = System.currentTimeMillis()
        }
        if (last.has("cw")) Shared.chargeW = last.optInt("cw")
        if (last.has("wf")) Shared.wifiInfo = last.optString("wf")
        if (last.has("tar")) Shared.tariff = last.optDouble("tar", 4.32)
        if (last.has("dwh")) { Shared.dayWh = last.optDouble("dwh"); Shared.dayUah = last.optDouble("duah") }
        last.optJSONObject("ch")?.let { o -> Shared.chSess = Shared.ChSess(o.optBoolean("a"), o.optLong("t0"), o.optLong("t1"), o.optDouble("s0"), o.optDouble("s1"), o.optDouble("v0"), o.optDouble("v1"), o.optDouble("wh"), o.optDouble("uah")) }
        Shared.remoteErr = ""
    }

    private fun pollViewer() {
        val lan = lanOk()
        if (viewerBusy || System.currentTimeMillis() - viewerAt < (if (lan) 4000 else 60000)) return
        val tp = prefs.getString("topic", "") ?: ""
        if (tp.isBlank()) { Shared.remoteErr = "Введіть код сервера в Налаштуваннях"; return }
        if (Shared.hubIp.isEmpty()) Shared.hubIp = prefs.getString("hubip", "") ?: ""
        if (Shared.tsIp.isEmpty()) Shared.tsIp = prefs.getString("tsip", "") ?: ""
        viewerBusy = true; viewerAt = System.currentTimeMillis()
        thread {
            var done = false
            if (lanOk()) {
                val j = hubGet("/s", 6000)
                if (j != null && j.has("t")) {
                    parseRemote(j); done = true
                    val lj = hubGet("/live?n=200", 6000)
                    if (lj != null && lj.has("t")) try { viewLive = PowerData.fromJson(lj) } catch (_: Exception) {}
                } else lanFail = System.currentTimeMillis()
            }
            if (!done || System.currentTimeMillis() - ntfyAt > 600_000) {
                try {
                    ntfyAt = System.currentTimeMillis()
                    val msgs = Net.fetch(tp)
                    var last: JSONObject? = null
                    for (j in msgs) {
                        val rows = j.optJSONArray("rows")
                        if (rows != null) for (i in 0 until rows.length()) {
                            val r = rows.getJSONArray(i)
                            db.addMinute(r.getLong(0), r.getDouble(1), r.getDouble(2), r.getDouble(3), r.getInt(4) == 1, r.getDouble(5))
                        }
                        val ev = j.optJSONArray("ev")
                        if (ev != null) for (i in 0 until ev.length()) { val e = ev.getJSONArray(i); db.upsertEvent(e.getLong(0), e.getLong(1)) }
                        try { db.dedupe() } catch (_: Exception) {}
                        last = j
                    }
                    if (last != null) { if (!done) parseRemote(last) }
                    else if (!done) Shared.remoteErr = "Від сервера ще немає даних (за 12 годин)"
                } catch (e: Exception) { if (!done) Shared.remoteErr = "Помилка: " + e.message }
            }
            viewerBusy = false
            h.post { render(false) }
        }
    }

    // ================= ЕКСПОРТ / ІМПОРТ / ОНОВЛЕННЯ =================
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val u = data?.data ?: return
        if (res != RESULT_OK) return
        if (req == 101) thread {
            try { contentResolver.openOutputStream(u)!!.use { Backup.export(this, it) }; h.post { Toast.makeText(this, "Збережено. Файл містить ключі Tuya — не передавайте його чужим", Toast.LENGTH_LONG).show() } }
            catch (e: Exception) { h.post { Toast.makeText(this, "Помилка експорту: " + e.message, Toast.LENGTH_LONG).show() } }
        }
        if (req == 102) thread {
            try {
                contentResolver.openInputStream(u)!!.use { Backup.import(this, it) }
                h.post {
                    Toast.makeText(this, "Імпортовано. Перезапускаю", Toast.LENGTH_LONG).show()
                    stopService(Intent(this, BridgeService::class.java)); recreate()
                }
            } catch (e: Exception) { h.post { Toast.makeText(this, "Помилка імпорту: " + e.message, Toast.LENGTH_LONG).show() } }
        }
    }
}
