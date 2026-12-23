package ua.home.gridguard

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

/** Журнал змін на телефоні: розетки відпали/повернулись, таймери, вимкнення. Зберігається 14 днів. */
object Journal {
    private var f: File? = null
    private var n = 0
    private val fmt = SimpleDateFormat("dd.MM HH:mm:ss", Locale.US)
    private val up = HashMap<String, Boolean>()

    @Synchronized fun init(ctx: Context) {
        if (f != null) return
        f = File(ctx.applicationContext.filesDir, "journal.txt")
        trim()
    }

    @Synchronized fun add(text: String) {
        val file = f ?: return
        try { file.appendText((System.currentTimeMillis() / 1000).toString() + "|" + text.replace('\n', ' ') + "\n") } catch (_: Exception) {}
        if (++n % 300 == 0) trim()
    }

    private fun trim() {
        val file = f ?: return
        try {
            if (!file.exists()) return
            val min = System.currentTimeMillis() / 1000 - 14 * 86400
            val keep = file.readLines().filter { (it.substringBefore('|').toLongOrNull() ?: 0L) >= min }.takeLast(6000)
            file.writeText(keep.joinToString("\n") + (if (keep.isEmpty()) "" else "\n"))
        } catch (_: Exception) {}
    }

    /** Викликається щоразу при опиті розетки; у журнал потрапляють лише зміни. */
    fun sock(id: String, name: String, ok: Boolean) {
        val prev = synchronized(this) { val p = up[id]; up[id] = ok; p }
        if (prev == null || prev != ok) add("UP|$id|$name|" + (if (ok) 1 else 0))
    }

    @Synchronized fun lines(hours: Int): List<Pair<Long, String>> {
        val file = f ?: return emptyList()
        val min = System.currentTimeMillis() / 1000 - hours * 3600L
        return try { file.readLines().mapNotNull { val t = it.substringBefore('|').toLongOrNull() ?: return@mapNotNull null; if (t >= min) Pair(t, it.substringAfter('|')) else null } } catch (_: Exception) { emptyList() }
    }

    /** Скільки часу розетка була на зв'язку за період (за змінами в журналі). */
    fun summary(hours: Int): List<String> {
        val now = System.currentTimeMillis() / 1000; val start = now - hours * 3600L
        val ls = lines(hours).filter { it.second.startsWith("UP|") }
        val out = ArrayList<String>()
        for (d in Devices.list(App.ctx)) {
            val ev = ls.filter { it.second.split('|').getOrNull(1) == d.id }.map { Pair(it.first, it.second.endsWith("|1")) }
            if (ev.isEmpty()) { out.add(d.name + ": даних немає"); continue }
            val st0 = ev.first(); var state = st0.second; var t = st0.first; var downSec = 0L; var drops = 0
            for ((ts, s) in ev) { if (!state) downSec += ts - t; if (state && !s) drops++; state = s; t = ts }
            if (!state) downSec += now - t
            val span = (now - ev.first().first).coerceAtLeast(60)
            val pct = ((1.0 - downSec.toDouble() / span) * 100).toInt().coerceIn(0, 100)
            val dm = downSec / 60
            out.add("${d.name}: на зв'язку $pct%, відпадала $drops раз, без зв'язку " + (if (dm >= 60) "${dm / 60} г ${dm % 60} хв" else "$dm хв"))
        }
        return out
    }

    /** Текст для Claude: зведення + журнал, нові зверху. */
    fun dump(hours: Int): String {
        val sb = StringBuilder("Зведення за $hours год:\n").append(summary(hours).joinToString("\n")).append("\n\nЖурнал:\n")
        for ((t, s) in lines(hours).asReversed()) sb.append(fmt.format(Date(t * 1000))).append("  ").append(s).append('\n')
        return sb.toString()
    }
}

/** Глобальний контекст застосунку для журналу. */
object App { lateinit var ctx: Context }
