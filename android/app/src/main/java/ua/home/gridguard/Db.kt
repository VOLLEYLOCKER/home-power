package ua.home.gridguard

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Історія назавжди: один рядок на хвилину (~15 МБ за рік). */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "gg.db", null, 2) {
    class Pt(val ts: Long, val g: Double, val b: Double, val p: Double, val onGrid: Boolean, val soc: Double)
    class Stats(val battWh: Double, val battMin: Int, val outages: Int, val totalWh: Double)

    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE m(ts INTEGER PRIMARY KEY, g REAL, b REAL, p REAL, ong INTEGER, soc REAL)")
        d.execSQL("CREATE TABLE ev(s INTEGER PRIMARY KEY, e INTEGER)")
        d.execSQL("CREATE TABLE sk(ts INTEGER, id TEXT, w REAL, PRIMARY KEY(ts, id))")
    }

    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) d.execSQL("CREATE TABLE IF NOT EXISTS sk(ts INTEGER, id TEXT, w REAL, PRIMARY KEY(ts, id))")
    }

    @Synchronized
    fun addMinute(ts: Long, g: Double, b: Double, p: Double, ong: Boolean, soc: Double) {
        val v = ContentValues()
        v.put("ts", ts); v.put("g", g); v.put("b", b); v.put("p", p); v.put("ong", if (ong) 1 else 0); v.put("soc", soc)
        writableDatabase.insertWithOnConflict("m", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun addSkMinute(ts: Long, id: String, w: Double) {
        val v = ContentValues(); v.put("ts", ts); v.put("id", id); v.put("w", w)
        writableDatabase.insertWithOnConflict("sk", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** (початок інтервалу, id, середня потужність) */
    @Synchronized
    fun skRows(from: Long, to: Long, step: Long): List<Triple<Long, String, Double>> {
        val out = ArrayList<Triple<Long, String, Double>>()
        val c = readableDatabase.rawQuery("SELECT (ts/$step)*$step, id, AVG(w) FROM sk WHERE ts>=$from AND ts<=$to GROUP BY 1,2 ORDER BY 1", null)
        while (c.moveToNext()) out.add(Triple(c.getLong(0), c.getString(1), c.getDouble(2)))
        c.close()
        return out
    }

    @Synchronized
    fun inTx(f: () -> Unit) {
        val d = writableDatabase
        d.beginTransaction()
        try { f(); d.setTransactionSuccessful() } finally { d.endTransaction() }
    }

    /** Пише в поточний JSON-об'єкт два поля: "m" (хвилини) і "ev" (відключення). */
    @Synchronized
    fun exportTo(w: android.util.JsonWriter) {
        w.name("m").beginArray()
        val c = readableDatabase.rawQuery("SELECT ts,g,b,p,ong,soc FROM m ORDER BY ts", null)
        while (c.moveToNext()) {
            w.beginArray(); w.value(c.getLong(0)); w.value(c.getDouble(1)); w.value(c.getDouble(2)); w.value(c.getDouble(3)); w.value(c.getLong(4)); w.value(c.getDouble(5)); w.endArray()
        }
        c.close(); w.endArray()
        w.name("ev").beginArray()
        val e = readableDatabase.rawQuery("SELECT s,e FROM ev ORDER BY s", null)
        while (e.moveToNext()) { w.beginArray(); w.value(e.getLong(0)); w.value(e.getLong(1)); w.endArray() }
        e.close(); w.endArray()
        w.name("sk").beginArray()
        val k = readableDatabase.rawQuery("SELECT ts,id,w FROM sk ORDER BY ts", null)
        while (k.moveToNext()) { w.beginArray(); w.value(k.getLong(0)); w.value(k.getString(1)); w.value(k.getDouble(2)); w.endArray() }
        k.close(); w.endArray()
    }

    @Synchronized
    fun outageStart(ts: Long) {
        upsertEvent(ts, 0)
    }

    /** Початок відключення: якщо вже є відкрите (або щойно закрите <2 хв тому) — продовжуємо його, а не створюємо нове. */
    @Synchronized
    fun beginOutage(ts: Long): Long {
        val d = writableDatabase
        d.rawQuery("SELECT s FROM ev WHERE e=0 ORDER BY s LIMIT 1", null).use { c -> if (c.moveToFirst()) return c.getLong(0) }
        d.rawQuery("SELECT s,e FROM ev ORDER BY s DESC LIMIT 1", null).use { c ->
            if (c.moveToFirst() && c.getLong(1) > 0 && ts - c.getLong(1) < 120) { val s0 = c.getLong(0); d.execSQL("UPDATE ev SET e=0 WHERE s=?", arrayOf<Any>(s0)); return s0 }
        }
        upsertEvent(ts, 0)
        return ts
    }

    /** Зливає дублі: відключення, що перетинаються або розділені менше ніж 2 хв, стають одним. */
    @Synchronized
    fun dedupe() {
        val d = writableDatabase
        val list = ArrayList<LongArray>()
        d.rawQuery("SELECT s,e FROM ev ORDER BY s", null).use { c -> while (c.moveToNext()) list.add(longArrayOf(c.getLong(0), c.getLong(1))) }
        val out = ArrayList<LongArray>()
        for (x in list) {
            val cur = out.lastOrNull()
            if (cur != null && (cur[1] == 0L || x[0] <= cur[1] + 120)) {
                cur[1] = if (cur[1] == 0L || x[1] == 0L) 0L else maxOf(cur[1], x[1])
            } else out.add(longArrayOf(x[0], x[1]))
        }
        if (out.size == list.size) return
        d.beginTransaction()
        try {
            d.execSQL("DELETE FROM ev")
            for (x in out) d.execSQL("INSERT INTO ev(s,e) VALUES(?,?)", arrayOf<Any>(x[0], x[1]))
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    }

    @Synchronized
    fun outageEnd(ts: Long) {
        writableDatabase.execSQL("UPDATE ev SET e=? WHERE e=0", arrayOf<Any>(ts))
    }

    @Synchronized
    fun upsertEvent(s: Long, e: Long) {
        val v = ContentValues(); v.put("s", s); v.put("e", e)
        writableDatabase.insertWithOnConflict("ev", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Відключення, що почались після from (нові зверху в списку не сортуємо — від старих до нових). */
    @Synchronized
    fun events(from: Long): List<LongArray> {
        val out = ArrayList<LongArray>()
        val c = readableDatabase.rawQuery("SELECT s,e FROM ev WHERE s>=? OR e=0 OR e>=? ORDER BY s", arrayOf(from.toString(), from.toString()))
        while (c.moveToNext()) out.add(longArrayOf(c.getLong(0), c.getLong(1)))
        c.close()
        return out
    }

    class Range(val wh: Double, val avg: Double, val peak: Double, val peakTs: Long, val socA: Double, val socB: Double)

    @Synchronized
    fun range(s: Long, e: Long): Range {
        val d = readableDatabase
        var wh = 0.0; var avg = 0.0; var pk = 0.0; var pts = 0L; var sa = -1.0; var sb = -1.0
        val c = d.rawQuery("SELECT SUM(p)/60.0, AVG(p), MAX(p) FROM m WHERE ts>=? AND ts<=?", arrayOf(s.toString(), e.toString()))
        if (c.moveToFirst() && !c.isNull(0)) { wh = c.getDouble(0); avg = c.getDouble(1); pk = c.getDouble(2) }
        c.close()
        val c2 = d.rawQuery("SELECT ts FROM m WHERE ts>=? AND ts<=? ORDER BY p DESC LIMIT 1", arrayOf(s.toString(), e.toString()))
        if (c2.moveToFirst()) pts = c2.getLong(0)
        c2.close()
        val c3 = d.rawQuery("SELECT soc FROM m WHERE ts>=? AND ts<=? ORDER BY ts LIMIT 1", arrayOf(s.toString(), e.toString()))
        if (c3.moveToFirst()) sa = c3.getDouble(0)
        c3.close()
        val c4 = d.rawQuery("SELECT soc FROM m WHERE ts>=? AND ts<=? ORDER BY ts DESC LIMIT 1", arrayOf(s.toString(), e.toString()))
        if (c4.moveToFirst()) sb = c4.getDouble(0)
        c4.close()
        return Range(wh, avg, pk, pts, sa, sb)
    }

    class Day(val dayIdx: Long, val battMin: Int, val wh: Double)

    @Synchronized
    fun byDay(from: Long, offsetSec: Long): List<Day> {
        val out = ArrayList<Day>()
        val c = readableDatabase.rawQuery(
            "SELECT (ts+?)/86400 AS d, SUM(CASE WHEN ong=0 THEN 1 ELSE 0 END), SUM(p)/60.0 FROM m WHERE ts>=? GROUP BY d ORDER BY d DESC LIMIT 14",
            arrayOf(offsetSec.toString(), from.toString()))
        while (c.moveToNext()) out.add(Day(c.getLong(0), c.getInt(1), c.getDouble(2)))
        c.close()
        return out
    }

    /** Хвилинні рядки (ts, напруга АКБ, навантаження Вт, є мережа) в проміжку. */
    @Synchronized
    fun minutes(s: Long, e: Long): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        val c = readableDatabase.rawQuery("SELECT ts,b,p,ong FROM m WHERE ts>=? AND ts<=? ORDER BY ts", arrayOf(s.toString(), e.toString()))
        while (c.moveToNext()) out.add(doubleArrayOf(c.getLong(0).toDouble(), c.getDouble(1), c.getDouble(2), c.getInt(3).toDouble()))
        c.close()
        return out
    }

    class Records(val longestOutage: Long, val maxP: Double, val minV: Double, val maxV: Double)

    @Synchronized
    fun records(from: Long): Records {
        val d = readableDatabase
        var lo = 0L; var mp = 0.0; var mn = 0.0; var mx = 0.0
        val c = d.rawQuery("SELECT MAX(e-s) FROM ev WHERE e>0", null)
        if (c.moveToFirst() && !c.isNull(0)) lo = c.getLong(0)
        c.close()
        val c2 = d.rawQuery("SELECT MAX(p), MIN(b), MAX(b) FROM m WHERE ts>=? AND b>8", arrayOf(from.toString()))
        if (c2.moveToFirst() && !c2.isNull(0)) { mp = c2.getDouble(0); mn = c2.getDouble(1); mx = c2.getDouble(2) }
        c2.close()
        return Records(lo, mp, mn, mx)
    }

    @Synchronized
    fun series(from: Long, to: Long): List<Pt> {
        val d = readableDatabase
        var start = from
        if (start <= 0) {
            val c = d.rawQuery("SELECT MIN(ts) FROM m", null)
            start = if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else to - 3600
            c.close()
        }
        val step = maxOf(60L, (to - start) / 120)
        val out = ArrayList<Pt>()
        val c = d.rawQuery(
            "SELECT (ts/?)*? AS t, AVG(g), AVG(b), AVG(p), MIN(ong), AVG(soc) FROM m WHERE ts>=? GROUP BY ts/? ORDER BY t",
            arrayOf(step.toString(), step.toString(), start.toString(), step.toString())
        )
        while (c.moveToNext()) out.add(Pt(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getDouble(3), c.getInt(4) == 1, c.getDouble(5)))
        c.close()
        return out
    }

    @Synchronized
    fun stats(from: Long): Stats {
        val d = readableDatabase
        var wh = 0.0; var min = 0; var tot = 0.0; var n = 0
        val c = d.rawQuery("SELECT SUM(CASE WHEN ong=0 THEN p ELSE 0 END)/60.0, SUM(CASE WHEN ong=0 THEN 1 ELSE 0 END), SUM(p)/60.0 FROM m WHERE ts>=?", arrayOf(from.toString()))
        if (c.moveToFirst()) { wh = c.getDouble(0); min = c.getInt(1); tot = c.getDouble(2) }
        c.close()
        val c2 = d.rawQuery("SELECT COUNT(*) FROM ev WHERE s>=?", arrayOf(from.toString()))
        if (c2.moveToFirst()) n = c2.getInt(0)
        c2.close()
        return Stats(wh, min, n, tot)
    }

    @Synchronized
    fun lastOutageStart(): Long {
        val c = readableDatabase.rawQuery("SELECT MAX(s) FROM ev", null)
        val r = if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        c.close()
        return r
    }

    companion object {
        @Volatile private var inst: Db? = null
        fun get(ctx: Context): Db = inst ?: synchronized(this) { inst ?: Db(ctx.applicationContext).also { inst = it } }
    }
}
