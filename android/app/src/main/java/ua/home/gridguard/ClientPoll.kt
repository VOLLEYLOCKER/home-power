package ua.home.gridguard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/** Клієнт у фоні: раз на 15 хв бере стан сервера, оновлює віджет і сповіщає, якщо розетка пропала більш ніж на 10 хв. */
object ClientPoll {
    private fun prefs(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun fetch(c: Context): JSONObject? {
        val p = prefs(c); val tp = p.getString("topic", "") ?: ""
        if (tp.isBlank()) return null
        for (k in listOf("hubip", "tsip")) {
            val ip = p.getString(k, "") ?: ""
            if (ip.isEmpty()) continue
            try {
                val u = URL("http://$ip:8787/s?k=" + URLEncoder.encode(tp, "UTF-8")).openConnection() as HttpURLConnection
                u.connectTimeout = 1500; u.readTimeout = 5000
                if (u.responseCode == 200) { val j = JSONObject(u.inputStream.bufferedReader().readText()); if (j.has("t")) return j }
            } catch (_: Exception) {}
        }
        return try {
            val u = URL("https://ntfy.sh/$tp/json?poll=1&since=12h").openConnection() as HttpURLConnection
            u.connectTimeout = 8000; u.readTimeout = 10000
            var out: JSONObject? = null
            if (u.responseCode in 200..299) u.inputStream.bufferedReader().useLines { s -> for (l in s) { if (l.isBlank()) continue
                try { val o = JSONObject(l); if (o.optString("event") == "message") { val m = JSONObject(o.optString("message")); if (m.has("soc")) out = m } } catch (_: Exception) {} } }
            out
        } catch (_: Exception) { null }
    }

    /** Приймає свіжий стан (з застосунку чи з фону). */
    fun onData(c: Context, j: JSONObject) {
        prefs(c).edit().putString("wsnap", j.toString()).putLong("wsnapAt", System.currentTimeMillis()).apply()
        try { checkOffline(c, j) } catch (_: Throwable) {}
        try { GridWidget.update(c) } catch (_: Throwable) {}
    }

    private fun checkOffline(c: Context, j: JSONObject) {
        val sa = j.optJSONArray("socks") ?: return
        val p = prefs(c); val now = System.currentTimeMillis()
        val since = JSONObject(p.getString("offsince", "{}") ?: "{}"); val sent = JSONObject(p.getString("offsent", "{}") ?: "{}")
        for (i in 0 until sa.length()) {
            val s = sa.getJSONObject(i); val id = s.getString("i")
            if (s.optInt("s", -1) < 0) {
                if (!since.has(id)) since.put(id, now)
                if (now - since.getLong(id) > 10 * 60_000L && !sent.has(id)) { sent.put(id, now); notify(c, id.hashCode(), "Розетка «" + s.getString("n") + "» пропала з Wi-Fi вже понад 10 хв") }
            } else { since.remove(id); sent.remove(id) }
        }
        p.edit().putString("offsince", since.toString()).putString("offsent", sent.toString()).apply()
    }

    private fun notify(c: Context, id: Int, text: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("plugs", "Розетки", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(5000 + (id and 0xFF), android.app.Notification.Builder(c, "plugs").setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("GridGuard").setContentText(text).setAutoCancel(true).setContentIntent(pi).build())
    }

    fun schedule(c: Context, on: Boolean) {
        val js = c.getSystemService(JobScheduler::class.java)
        if (!on) { js.cancel(7701); return }
        js.schedule(JobInfo.Builder(7701, ComponentName(c, PollJob::class.java)).setPeriodic(15 * 60_000L)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
    }
}

class PollJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread { try { ClientPoll.fetch(this)?.let { ClientPoll.onData(this, it) } } catch (_: Throwable) {}; jobFinished(p, false) }
        return true
    }
    override fun onStopJob(p: JobParameters) = true
}

class GridWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { update(c) }
    companion object {
        fun update(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            val ids = m.getAppWidgetIds(ComponentName(c, GridWidget::class.java))
            if (ids.isEmpty()) return
            val p = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
            val j = try { JSONObject(p.getString("wsnap", "") ?: "") } catch (_: Exception) { null }
            val v = RemoteViews(c.packageName, R.layout.widget)
            if (j == null || !j.has("soc")) { v.setTextViewText(R.id.wt, "GridGuard"); v.setTextViewText(R.id.ws, "відкрийте застосунок"); v.setTextViewText(R.id.wp, ""); v.setTextViewText(R.id.wv, "") }
            else {
                val ok = j.optBoolean("ok"); val soc = j.optDouble("soc"); val now = System.currentTimeMillis() / 1000
                v.setInt(R.id.wroot, "setBackgroundResource", if (ok) R.drawable.w_on else R.drawable.w_off)
                v.setTextViewText(R.id.wt, if (ok) "СВІТЛО Є" else "СВІТЛА НЕМАЄ")
                v.setTextColor(R.id.wt, if (ok) 0xFF1A1300.toInt() else 0xFFFFFFFF.toInt())
                val o = j.optLong("o", 0)
                val mins = if (!ok && o > 0) (now - o) / 60 else -1
                v.setTextViewText(R.id.ws, if (mins >= 0) "вже " + (if (mins >= 60) "${mins / 60} г ${mins % 60} хв" else "$mins хв") else "")
                v.setTextColor(R.id.ws, if (ok) 0xFF5A4500.toInt() else 0xFFFCA5A5.toInt())
                v.setTextViewText(R.id.wp, "${soc.toInt()}%")
                v.setTextColor(R.id.wp, when { soc > 75 -> 0xFF2CE59B; soc > 50 -> 0xFFA3E635; soc > 25 -> 0xFFF59E0B; else -> 0xFFEF4444 }.toInt())
                val left = j.optInt("left", 0)
                v.setTextViewText(R.id.wv, "%.1f В".format(j.optDouble("b")).replace('.', ',') + (if (!ok && left > 0) " · ще " + (if (left >= 60) "${left / 60} г" else "$left хв") else ""))
                v.setTextColor(R.id.wv, if (ok) 0xFF5A4500.toInt() else 0xFF8FA3B5.toInt())
            }
            v.setOnClickPendingIntent(R.id.wroot, PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            for (id in ids) m.updateAppWidget(id, v)
        }
    }
}
