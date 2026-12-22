package ua.home.gridguard

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

/** Один файл: налаштування, ключі розеток Tuya і вся історія. Для перенесення сервера на інший телефон. */
object Backup {
    private val files = listOf("cfg", "tuya_lan")

    fun export(ctx: Context, out: OutputStream) {
        val w = JsonWriter(OutputStreamWriter(out, "UTF-8"))
        w.beginObject(); w.name("v").value(1L)
        for (f in files) {
            w.name(f).beginObject()
            for ((k, v) in ctx.getSharedPreferences(f, Context.MODE_PRIVATE).all) {
                w.name(k).beginArray()
                when (v) {
                    is Boolean -> { w.value("b"); w.value(v) }
                    is Long -> { w.value("l"); w.value(v) }
                    is Int -> { w.value("l"); w.value(v.toLong()) }
                    is Float -> { w.value("d"); w.value(v.toDouble()) }
                    is Set<*> -> { w.value("ss"); w.beginArray(); for (x in v) w.value(x.toString()); w.endArray() }
                    else -> { w.value("s"); w.value(v.toString()) }
                }
                w.endArray()
            }
            w.endObject()
        }
        Db.get(ctx).exportTo(w)
        w.endObject(); w.flush()
    }

    fun import(ctx: Context, inp: InputStream) {
        val r = JsonReader(InputStreamReader(inp, "UTF-8"))
        val db = Db.get(ctx)
        r.beginObject()
        while (r.hasNext()) {
            val n = r.nextName()
            when {
                n in files -> {
                    val e = ctx.getSharedPreferences(n, Context.MODE_PRIVATE).edit()
                    r.beginObject()
                    while (r.hasNext()) {
                        val k = r.nextName()
                        r.beginArray()
                        val t = r.nextString()
                        when (t) {
                            "b" -> e.putBoolean(k, r.nextBoolean())
                            "l" -> e.putLong(k, r.nextLong())
                            "d" -> e.putFloat(k, r.nextDouble().toFloat())
                            "ss" -> { val s = HashSet<String>(); r.beginArray(); while (r.hasNext()) s.add(r.nextString()); r.endArray(); e.putStringSet(k, s) }
                            else -> e.putString(k, r.nextString())
                        }
                        r.endArray()
                    }
                    r.endObject()
                    e.apply()
                }
                n == "m" -> db.inTx {
                    r.beginArray()
                    while (r.hasNext()) {
                        r.beginArray()
                        val ts = r.nextLong(); val g = r.nextDouble(); val b = r.nextDouble(); val p = r.nextDouble(); val on = r.nextInt(); val soc = r.nextDouble()
                        r.endArray()
                        db.addMinute(ts, g, b, p, on == 1, soc)
                    }
                    r.endArray()
                }
                n == "sk" -> db.inTx {
                    r.beginArray()
                    while (r.hasNext()) { r.beginArray(); val ts = r.nextLong(); val id = r.nextString(); val w = r.nextDouble(); r.endArray(); db.addSkMinute(ts, id, w) }
                    r.endArray()
                }
                n == "ev" -> {
                    r.beginArray()
                    while (r.hasNext()) { r.beginArray(); val s = r.nextLong(); val e = r.nextLong(); r.endArray(); db.upsertEvent(s, e) }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
    }
}
