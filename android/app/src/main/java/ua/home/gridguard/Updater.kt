package ua.home.gridguard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Самооновлення: беремо найновіший APK з GitHub Releases (репозиторій публічний, ключі не потрібні). */
object Updater {
    private const val API = "https://api.github.com/repos/VOLLEYLOCKER/home-power/releases/tags/latest"
    private const val ACTION = "ua.home.gridguard.INSTALL_RESULT"
    @Volatile private var busy = false
    @Volatile var info: String = ""
    @Volatile var stage: String = ""
    @Volatile var pct: Int = -1
    @Volatile var available: Long = 0

    fun version(ctx: Context): Long = myVersion(ctx)

    private fun myVersion(ctx: Context): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    private fun get(u: String): HttpURLConnection {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "GridGuard")
        return c
    }

    @Volatile private var lastTry = 0L
    fun check(ctx: Context, manual: Boolean) {
        // Клієнт (телефон у режимі перегляду) сам не оновлюється: лише за ручним натисканням у налаштуваннях
        if (!manual && ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE).getString("mode", "hub") == "view") return
        if (busy) return
        if (System.currentTimeMillis() - lastTry < (if (manual) 60_000L else 20 * 60_000L)) return // не спамимо спробами встановлення
        lastTry = System.currentTimeMillis()
        busy = true
        stage = "Сервер перевіряє оновлення"; pct = -1
        try {
            val c = get(API)
            if (c.responseCode !in 200..299) { info = "GitHub: код ${c.responseCode}"; stage = "Помилка: " + info; return }
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            val remote = j.optString("name").removePrefix("v").trim().toLongOrNull() ?: run { info = "Немає номера версії"; return }
            val mine = myVersion(ctx)
            available = remote
            if (remote <= mine) { info = "Встановлена остання версія ($mine)"; stage = "Остання версія"; return }
            val assets = j.optJSONArray("assets")
            if (assets == null || assets.length() == 0) { info = "У релізі немає файлу"; return }
            if (!canInstall(ctx)) { info = "Є нова версія $remote, але не дозволено встановлення"; notifyText(ctx, "Є нова версія GridGuard. Відкрийте Налаштування і дозвольте оновлення"); return }
            info = "Завантажую версію $remote…"; stage = "Сервер завантажує v$remote"; pct = 0
            ctx.cacheDir.listFiles()?.filter { it.name.startsWith("update") && it.name.endsWith(".apk") }?.forEach { try { it.delete() } catch (_: Exception) {} }
            val f = File(ctx.cacheDir, "update-$remote-${System.currentTimeMillis() / 1000}.apk")
            val d = get(assets.getJSONObject(0).getString("browser_download_url"))
            d.connectTimeout = 15000; d.readTimeout = 60000
            val total = d.contentLengthLong
            d.inputStream.use { i -> f.outputStream().use { o ->
                val buf = ByteArray(32768); var done = 0L
                while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n; if (total > 0) pct = (done * 100 / total).toInt().coerceIn(0, 99) }
            } }
            if (f.length() < 100_000) { info = "Файл оновлення пошкоджено"; return }
            Shared.log("Оновлення: файл завантажено (${f.length() / 1024} КБ), передаю системі")
            stage = "Сервер встановлює v$remote"; pct = -1
            install(ctx, f)
            info = "Чекаю відповіді системи про версію $remote…"
        } catch (e: Exception) { info = "Оновлення: " + e.message; stage = "Помилка: " + e.message; pct = -1 }
        finally { busy = false }
    }

    private fun install(ctx: Context, f: File) {
        val pi = ctx.packageManager.packageInstaller
        // Старі незавершені сесії (їх лишають попередні спроби й подвійні запуски) блокують файл: «Session file in use». Закриваємо всі.
        try { for (si in pi.mySessions) { try { pi.abandonSession(si.sessionId) } catch (_: Exception) {} } } catch (_: Exception) {}
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            f.inputStream().use { i -> s.openWrite("gg.apk", 0, f.length()).use { o -> i.copyTo(o); s.fsync(o) } }
            val rcv = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
                    Shared.log("Оновлення: статус $st " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""))
                    if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                        @Suppress("DEPRECATION") val act = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if (act != null) {
                            act.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            info = "Підтвердіть встановлення у вікні системи"; stage = "Потрібне підтвердження на сервера (система просить)"
                            try { c.startActivity(act) } catch (_: Exception) {}
                            val pend = PendingIntent.getActivity(c, 1, act, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                            notifyText(c, "Натисніть, щоб встановити оновлення GridGuard", pend)
                        }
                    } else if (st != PackageInstaller.STATUS_SUCCESS) {
                        info = "Не вдалось встановити (код $st): " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE); stage = "Помилка: " + info
                        Shared.log(info)
                        try { c.applicationContext.unregisterReceiver(this) } catch (_: Exception) {}
                    }
                }
            }
            val app = ctx.applicationContext
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(rcv, IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(rcv, IntentFilter(ACTION))
            val pend = PendingIntent.getBroadcast(app, id, Intent(ACTION).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pend.intentSender)
        }
    }

    private fun notifyText(ctx: Context, text: String, pend: PendingIntent? = null) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("upd", "Оновлення", NotificationManager.IMPORTANCE_DEFAULT))
        val b = android.app.Notification.Builder(ctx, "upd").setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("GridGuard").setContentText(text).setAutoCancel(true)
        if (pend != null) b.setContentIntent(pend)
        nm.notify(30, b.build())
    }
}
