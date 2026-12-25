package ua.home.gridguard

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

/** Докладний запис «кожну секунду»: мережа, АКБ, навантаження, заряд і по кожній розетці стан/Вт/В/А. Лише на сервері, у файлі. */
object Telemetry {
    private const val MAX = 40L * 1024 * 1024
    private var last = 0L
    private var wrote = false

    private fun file() = File(App.ctx.filesDir, "tel.csv")

    @Synchronized
    fun add(g: Char, gridV: Double, batt: Double, inv: Double, pLoad: Int, loadA: Double, gridA: Double, chW: Int, soc: Double) {
        val now = System.currentTimeMillis()
        if (now - last < 1000) return
        last = now
        try {
            val f = file()
            val devs = Devices.list(App.ctx)
            val sb = StringBuilder()
            if (!f.exists() || f.length() == 0L) {
                sb.append("t,g,gridV,battV,invV,loadW,loadA,gridA,chargeW,soc")
                for (d in devs) sb.append(",").append(d.name.replace(',', ' ')).append(" on;W;V;A")
                sb.append('\n')
            }
            sb.append(now / 1000).append(',').append(g).append(',').append("%.1f".format(java.util.Locale.US, gridV)).append(',').append("%.2f".format(java.util.Locale.US, batt)).append(',').append("%.1f".format(java.util.Locale.US, inv))
                .append(',').append(pLoad).append(',').append("%.1f".format(java.util.Locale.US, loadA)).append(',').append("%.1f".format(java.util.Locale.US, gridA)).append(',').append(chW).append(',').append("%.1f".format(java.util.Locale.US, soc))
            for (d in devs) {
                val on = when (Shared.socks.firstOrNull { it.id == d.id }?.on) { true -> "1"; false -> "0"; else -> "-" }
                sb.append(',').append(on).append(';').append(Shared.watts[d.id]?.let { "%.1f".format(java.util.Locale.US, it) } ?: "").append(';')
                    .append(Shared.volts[d.id]?.let { "%.1f".format(java.util.Locale.US, it) } ?: "").append(';').append(Shared.amps[d.id]?.let { "%.3f".format(java.util.Locale.US, it) } ?: "")
            }
            sb.append('\n')
            f.appendBytes(sb.toString().toByteArray())
            if (f.length() > MAX) trim(f)
            wrote = true
        } catch (_: Throwable) {}
    }

    private fun trim(f: File) {
        val all = f.readBytes(); val cut = all.size / 2
        var i = cut; while (i < all.size && all[i] != '\n'.code.toByte()) i++
        val head = all.copyOfRange(0, all.indexOf('\n'.code.toByte()) + 1)
        f.writeBytes(head + all.copyOfRange(i + 1, all.size))
    }

    /** Останні [hours] годин у gzip. */
    @Synchronized
    fun gz(hours: Int): ByteArray? {
        val f = file(); if (!f.exists()) return null
        val from = System.currentTimeMillis() / 1000 - hours * 3600L
        val bo = ByteArrayOutputStream()
        GZIPOutputStream(bo).bufferedWriter().use { w ->
            f.bufferedReader().useLines { seq ->
                var first = true
                for (l in seq) {
                    if (first) { w.write(l); w.write("\n"); first = false; continue }
                    val t = l.substringBefore(',').toLongOrNull() ?: continue
                    if (t >= from) { w.write(l); w.write("\n") }
                }
            }
        }
        return bo.toByteArray()
    }
}
