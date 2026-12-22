package ua.home.gridguard

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Shared {
    class Live(
        val ts: Long, val state: Int, val batt: Double, val inv: Double, val grid: Double,
        val pLoad: Int, val loadPct: Int, val loadA: Double, val gridA: Double
    )

    /** Дані, які прийшли від станції дружині/з інтернету (режим перегляду). */
    class Remote(val ts: Long, val grid: Double, val batt: Double, val soc: Double, val pLoad: Int,
                 val leftMin: Int, val gridOk: Boolean, val outageStart: Long, val loadPct: Int)

    class ChSess(val active: Boolean, val t0: Long, val t1: Long, val s0: Double, val s1: Double, val v0: Double, val v1: Double, val wh: Double, val uah: Double)
    @Volatile var chSess: ChSess? = null
    @Volatile var tariff: Double = 4.32
    @Volatile var dayWh: Double = 0.0
    @Volatile var dayUah: Double = 0.0

    @Volatile var status: String = "Не запущено"
    @Volatile var live: Live? = null
    @Volatile var gridOk: Boolean? = null
    @Volatile var outageStart: Long = 0
    @Volatile var soc: Double = -1.0       // згладжений заряд, %
    @Volatile var loadAvg: Double = 0.0    // згладжене навантаження, Вт
    @Volatile var remote: Remote? = null
    @Volatile var remoteErr: String = ""
    class Sample(val ts: Long, val w: DoubleArray, val chg: Int, val inv: Int)
    /** Останні ~години: потужність кожної розетки кожні 3 с (станція). */
    val ring = ArrayList<Sample>()

    /** Розетка для показу: on/w можуть бути null (невідомо). */
    class Sock(val id: String, val name: String, val on: Boolean?, val w: Double?, val cut: Boolean, val v: Double? = null, val a: Double? = null, val k: Double? = null)
    /** Станція — локальний опит, перегляд — те, що прийшло від станції. */
    @Volatile var socks: List<Sock> = emptyList()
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

    /** Заряд з напруги (NMC 6S: 20,6 В — порожньо, 24,2 В — повно). Це оцінка, а не точний вимір. */
    fun socFromV(v: Double): Double {
        val t = arrayOf(
            20.6 to 0.0, 21.4 to 5.0, 22.0 to 12.0, 22.6 to 22.0, 23.0 to 32.0, 23.3 to 45.0,
            23.6 to 60.0, 23.9 to 75.0, 24.1 to 90.0, 24.2 to 100.0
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
        while (lines.size > 60) lines.removeAt(0)
    }

    @Synchronized
    fun logText(): String = lines.asReversed().joinToString("\n")
}
