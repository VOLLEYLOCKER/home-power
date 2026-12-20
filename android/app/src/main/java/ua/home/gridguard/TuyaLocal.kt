package ua.home.gridguard

import android.content.Context
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Локальне керування розетками по Wi-Fi (без хмари). Ключі беремо з хмари один раз, IP шукаємо скануванням порту 6668. */
object TuyaLocal {
    @Volatile var ctx: Context? = null
    private val conn = ConcurrentHashMap<String, Pair<String, Int>>() // id -> ip, версія
    private val scanLock = Any()
    @Volatile private var lastScan = 0L

    private fun p() = ctx?.getSharedPreferences("tuya_lan", Context.MODE_PRIVATE)

    fun saveKey(id: String, key: String) { if (key.isNotBlank()) p()?.edit()?.putString("lk_$id", key)?.apply() }
    fun hasKey(id: String) = !(p()?.getString("lk_$id", "") ?: "").isNullOrBlank()
    private fun key(id: String) = p()?.getString("lk_$id", "") ?: ""

    private fun loadCache(id: String): Pair<String, Int>? {
        conn[id]?.let { return it }
        val ip = p()?.getString("ip_$id", "") ?: ""
        val v = p()?.getInt("ver_$id", 0) ?: 0
        if (ip.isNotBlank() && v > 0) { val r = ip to v; conn[id] = r; return r }
        return null
    }

    private fun remember(id: String, ip: String, v: Int) {
        conn[id] = ip to v
        p()?.edit()?.putString("ip_$id", ip)?.putInt("ver_$id", v)?.apply()
    }

    private fun forget(id: String) { conn.remove(id); p()?.edit()?.remove("ip_$id")?.remove("ver_$id")?.apply() }

    /** Тихий запит стану: true/false — вмикач; null — не вдалося локально. Потужність кладе в Shared.watts. */
    fun status(id: String): Boolean? {
        val m = dps(id) ?: return null
        val on = m["1"] ?: m["switch_1"] ?: return null
        return on == "true"
    }

    fun dps(id: String): Map<String, String>? {
        if (!hasKey(id)) return null
        val tryOnce = {
            val c = loadCache(id)
            if (c == null) null else try {
                TuyaLan(c.first, id, key(id), c.second, 1500).use { l ->
                    val m = l.query()
                    m["19"]?.toDoubleOrNull()?.let { Shared.watts[id] = it / 10.0 }
                    m
                }
            } catch (_: Exception) { null }
        }
        var r = tryOnce()
        if (r == null && loadCache(id) != null) { forget(id); }
        if (r == null) { discover(false); r = tryOnce() }
        return r
    }

    /** true — розетка прийняла команду локально. */
    fun setSwitch(id: String, on: Boolean): Boolean {
        if (!hasKey(id)) return false
        for (attempt in 0..1) {
            val c = loadCache(id)
            if (c != null) {
                try {
                    TuyaLan(c.first, id, key(id), c.second, 1500).use { l -> if (l.setSwitch("1", on)) return true }
                } catch (_: Exception) {}
                forget(id)
            }
            if (attempt == 0) discover(false)
        }
        return false
    }

    private fun localPrefix(): String? {
        try {
            val ifs = NetworkInterface.getNetworkInterfaces().toList().sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            for (i in ifs) {
                if (!i.isUp || i.isLoopback) continue
                for (a in i.inetAddresses) {
                    val h = a.hostAddress ?: continue
                    if (a is java.net.Inet4Address && a.isSiteLocalAddress) return h.substringBeforeLast('.') + "."
                }
            }
        } catch (_: Exception) {}
        return null
    }

    /** Скануємо /24 на відкритий порт 6668 і підбираємо до хостів наші розетки за ключем. Повертає звіт. */
    fun discover(force: Boolean): String {
        synchronized(scanLock) {
            val now = System.currentTimeMillis()
            if (!force && now - lastScan < 60_000) return "щойно сканували"
            lastScan = now
            val prefix = localPrefix() ?: return "немає Wi-Fi мережі"
            val ids = Devices.list(ctx!!).map { it.id }.filter { hasKey(it) && loadCache(it) == null }
            if (ids.isEmpty()) return "усі розетки вже знайдені"
            val open = java.util.Collections.synchronizedList(ArrayList<String>())
            val pool = Executors.newFixedThreadPool(48)
            for (n in 1..254) pool.execute {
                val ip = prefix + n
                try { Socket().use { it.connect(InetSocketAddress(ip, TuyaLan.PORT), 500); open.add(ip) } } catch (_: Exception) {}
            }
            pool.shutdown(); pool.awaitTermination(20, TimeUnit.SECONDS)
            val left = java.util.Collections.synchronizedList(ids.toMutableList())
            val found = java.util.Collections.synchronizedList(ArrayList<String>())
            val pool2 = Executors.newFixedThreadPool(8)
            for (ip in open) pool2.execute {
                for (id in ArrayList(left)) {
                    if (!left.contains(id)) continue
                    for (v in intArrayOf(34, 35, 33)) {
                        try {
                            TuyaLan(ip, id, key(id), v, 1000).use { l -> l.query() }
                            remember(id, ip, v); left.remove(id)
                            found.add("${Devices.list(ctx!!).firstOrNull { it.id == id }?.name ?: id} → $ip (v${v / 10.0})")
                            break
                        } catch (_: Exception) {}
                    }
                    if (!left.contains(id)) break
                }
            }
            pool2.shutdown(); pool2.awaitTermination(40, TimeUnit.SECONDS)
            return "Wi-Fi: знайдено ${found.size} з ${ids.size}, хостів з портом: ${open.size}" + (if (found.isEmpty()) "" else "\n" + found.joinToString("\n"))
        }
    }
}
