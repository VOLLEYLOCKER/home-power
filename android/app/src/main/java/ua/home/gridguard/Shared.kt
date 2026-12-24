package ua.home.gridguard

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Shared {
    @Volatile var sockUp: String = ""
    @Volatile var pubOk = true
    @Volatile var pubAt = 0L
    /** Станцією може бути ТІЛЬКИ телефон біля інвертора (Galaxy A51). Усі інші пристрої завжди «перегляд»: два телефони-сервера ламають Bluetooth і розетки. */
    fun stationAllowed(): Boolean = android.os.Build.MODEL.uppercase().startsWith("SM-A51")
    class Live(
        val ts: Long, val state: Int, val batt: Double, val inv: Double, val grid: Double,
        val pLoad: Int, val loadPct: Int, val loadA: Double, val gridA: Double
    )

    /** Дані, які прийшли від сервера дружині/з інтернету (режим перегляду). */
    class Remote(val ts: Long, val grid: Double, val batt: Double, val soc: Double, val pLoad: Int,
                 val leftMin: Int, val gridOk: Boolean, val outageStart: Long, val loadPct: Int)

    class ChSess(val active: Boolean, val t0: Long, val t1: Long, val s0: Double, val s1: Double, val v0: Double, val v1: Double, val wh: Double, val uah: Double)
    @Volatile var chSess: ChSess? = null
    @Volatile var tariff: Double = 4.32
    @Volatile var dayWh: Double = 0.0
    @Volatile var dayUah: Double = 0.0

    @Volatile var status: String = "Не запущено"
    /** Таймери, які стоять у самих розетках: id -> (коли спрацює, мс; true=вимкне / false=увімкне). */
    val timers = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()
    @Volatile var live: Live? = null
    @Volatile var gridOk: Boolean? = null
    @Volatile var outageStart: Long = 0
    @Volatile var soc: Double = -1.0       // згладжений заряд, %
    @Volatile var loadAvg: Double = 0.0    // згладжене навантаження, Вт
    @Volatile var remote: Remote? = null
    @Volatile var remoteErr: String = ""
    class Sample(val ts: Long, val w: DoubleArray, val chg: Int, val inv: Int)
    /** Останні ~години: потужність кожної розетки кожні 3 с (сервер). */
    val ring = ArrayList<Sample>()

    /** Розетка для показу: on/w можуть бути null (невідомо). */
    class Sock(val id: String, val name: String, val on: Boolean?, val w: Double?, val cut: Boolean, val v: Double? = null, val a: Double? = null, val k: Double? = null)
    /** Сервер — локальний опит, перегляд — те, що прийшло від сервера. */
    @Volatile var socks: List<Sock> = emptyList()
    @Volatile var okSince: Long = 0   // коли востаннє повернулось світло (с)
    @Volatile var chargeW: Int = 0   // потужність зарядки батарей від мережі, Вт
    @Volatile var curLoadLevel: Int = 0
    @Volatile var hubIp: String = ""
    @Volatile var tsIp: String = ""
    @Volatile var wifiInfo: String = ""
    @Volatile var routerGw: String = ""
    @Volatile var viaTs: Boolean = false
    @Volatile var socksAt: Long = 0

    fun loadLevel(p: Int) = when { p >= 2000 -> 3; p >= 1000 -> 2; p >= 400 -> 1; else -> 0 }
    fun loadText(l: Int) = when (l) { 3 -> "ТРИВОГА! Ви використовуєте більше, ніж 2 кВт"; 2 -> "Ви використовуєте більше, ніж 1 кВт"; 1 -> "Ви використовуєте більше, ніж 400 Вт"; else -> "" }

    /** Остання потужність кожної розетки, Вт (локальне опитування). */
    val watts = java.util.concurrent.ConcurrentHashMap<String, Double>()
    val volts = java.util.concurrent.ConcurrentHashMap<String, Double>()
    val amps = java.util.concurrent.ConcurrentHashMap<String, Double>()
    val kwhs = java.util.concurrent.ConcurrentHashMap<String, Double>()

    /** Корисна ємність батарей до відключення інвертора (20,6 В), Вт·год з боку батареї. Виміряно з відключень 21–22.12.2026 + оцінка для верхньої частини. */
    fun capOf(s: String?): Double { val v = s?.trim()?.toDoubleOrNull() ?: return 5300.0; return if (v == 2800.0) 5300.0 else v }

    /**
     * Заряд з напруги: частка корисної енергії (20,6 В = 0%, 24,0 В = 100%).
     * До 22,2 В — по ВИМІРЯНИХ відключеннях (1,24 кВт·год між 20,6 і 22,0 В), вище — оцінка за формою кривої NMC.
     */
    fun socFromV(v: Double): Double {
        val t = arrayOf(
            20.6 to 0.0, 20.7 to 2.0, 20.8 to 3.5, 20.9 to 5.0, 21.0 to 6.8, 21.1 to 8.5, 21.2 to 11.0, 21.3 to 13.2, 21.4 to 15.0, 21.5 to 17.0,
            21.6 to 19.0, 21.7 to 20.8, 21.8 to 21.9, 21.9 to 22.7, 22.0 to 23.4, 22.2 to 32.0, 22.8 to 57.0, 23.0 to 63.0, 23.4 to 77.0, 23.7 to 88.0, 24.0 to 100.0
        )
        if (v <= t[0].first) return 0.0
        if (v >= t.last().first) return 100.0
        for (i in 1 until t.size) if (v <= t[i].first) {
            val (v0, p0) = t[i - 1]; val (v1, p1) = t[i]
            return p0 + (p1 - p0) * (v - v0) / (v1 - v0)
        }
        return 100.0
    }

    /** Скільки хвилин залишилось на батареї при поточному навантаженні (ККД ~90%). */
    fun leftMinutes(socPct: Double, loadW: Double, capWh: Double): Int {
        val wh = socPct / 100.0 * capWh * 0.9
        return (wh / maxOf(loadW, 30.0) * 60).toInt()
    }

    private val lines = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun log(s: String) {
        lines.add(fmt.format(Date()) + "  " + s)
        if (!s.startsWith("Регістри:") && !s.startsWith("Wi-Fi сервера:")) try { Journal.add(s) } catch (_: Throwable) {}
        while (lines.size > 60) lines.removeAt(0)
    }

    @Synchronized
    fun logText(): String = lines.asReversed().joinToString("\n")
}
