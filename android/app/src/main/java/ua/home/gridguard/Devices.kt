package ua.home.gridguard

import android.content.Context

/** Усі розетки Tuya. cut — вимикати при зникненні світла; restoreMin — через скільки хв після паузи вмикати назад (null — не вмикати). */
object Devices {
    class Dev(val id: String, val name: String, val cut: Boolean, val restoreMin: Int?)

    fun list(ctx: Context): List<Dev> {
        val l = ArrayList<Dev>()
        l.add(Dev("bf9f8c99ac8efc251eii9s", "Великий бойлер", true, 0))
        l.add(Dev("bf17f801d08495a5644cds", "Маленький бойлер", true, 5))
        l.add(Dev("bf4ffa26cf268e7fabyum7", "Осушувач", true, 15))
        l.add(Dev("bf8298e71c215b7391sbr3", "Обігрівач", true, 10))
        l.add(Dev("bf704dab6411e7005ehksz", "Кухонна техніка", false, null))
        l.add(Dev("bfcf8d029ddb643a940bax", "Холодильник + посудомийка", false, null))
        l.add(Dev("bf88f44fd2f19e1539nbjh", "Кондиціонер", false, null))
        return l
    }

    /** План увімкнення розеток: «id|час|спроби». Лежить у налаштуваннях, тому не губиться при перезапуску застосунку. */
    fun planRestore(ctx: Context, baseMin: Int, only: Set<String>? = null) {
        val p = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val set = HashSet(p.getStringSet("rplan", emptySet()) ?: emptySet())
        val now = System.currentTimeMillis()
        for (d in list(ctx).filter { it.cut }) {
            val m = d.restoreMin ?: continue
            if (only != null && d.id !in only) continue
            set.removeAll { it.startsWith(d.id + "|") }
            set.add(d.id + "|" + (now + (baseMin + m) * 60_000L) + "|0")
        }
        p.edit().putStringSet("rplan", set).apply()
    }
}
