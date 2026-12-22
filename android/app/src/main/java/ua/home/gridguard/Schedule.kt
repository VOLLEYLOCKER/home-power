package ua.home.gridguard

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import kotlin.concurrent.thread

/** Графік ДТЕК (той самий файл, що читає робот): наступне відключення для черги GPV17.1. */
object Schedule {
    private const val URL_ = "https://raw.githubusercontent.com/Baskerville42/outage-data-ua/main/data/dnipro.json"
    private const val QUEUE = "GPV17.1"
    @Volatile var outages: List<LongArray> = emptyList()
    @Volatile private var fetched = 0L

    private fun cells(h: JSONObject?): BooleanArray {
        val out = BooleanArray(48)
        for (i in 1..24) {
            val v = h?.optString(i.toString(), "yes") ?: "yes"
            val (a, b) = when (v) {
                "no", "maybe" -> true to true
                "first", "mfirst" -> true to false
                "second", "msecond" -> false to true
                else -> false to false
            }
            out[(i - 1) * 2] = a; out[(i - 1) * 2 + 1] = b
        }
        return out
    }

    fun refresh() {
        val now = System.currentTimeMillis()
        if (now - fetched < 10 * 60_000L) return
        fetched = now
        thread {
            try {
                val c = URL(URL_).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 10000
                val root = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val fact = root.optJSONObject("fact")?.optJSONObject("data")
                val preset = root.optJSONObject("preset")?.optJSONObject("data")?.optJSONObject(QUEUE)
                val cal = Calendar.getInstance()
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                cal.add(Calendar.DAY_OF_YEAR, -1)
                val origin = cal.timeInMillis
                val all = ArrayList<Boolean>()
                for (k in 0 until 4) {
                    val day = cal.timeInMillis / 1000
                    var h: JSONObject? = fact?.optJSONObject(day.toString())?.optJSONObject(QUEUE)
                    if (h == null) {
                        val iso = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1
                        h = preset?.optJSONObject(iso.toString())
                    }
                    for (b in cells(h)) all.add(b)
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
                val res = ArrayList<LongArray>()
                var cur = -1L
                for (i in all.indices) {
                    val t = origin + i * 30 * 60_000L
                    if (all[i] && cur < 0) cur = t
                    else if (!all[i] && cur >= 0) { res.add(longArrayOf(cur, t)); cur = -1 }
                }
                if (cur >= 0) res.add(longArrayOf(cur, origin + all.size * 30 * 60_000L))
                outages = res
            } catch (e: Exception) { Shared.log("Графік ДТЕК: " + e.message); fetched = 0 }
        }
    }

    /** Найближче відключення, яке ще не закінчилось: [початок, кінець] у мс. */
    fun next(now: Long): LongArray? = outages.firstOrNull { it[1] > now }
}
