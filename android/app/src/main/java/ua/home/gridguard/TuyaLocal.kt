package ua.home.gridguard

import android.content.Context
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Локальне керування розетками по Wi-Fi (без хмари). Ключі беремо з хмари один раз, IP шукаємо скануванням порту 6668. */
object TuyaLocal {
    @Volatile var ctx: Context? = null
    /** Мережа Wi-Fi телефону. Без прив'язки Android може слати запити до розеток (192.168.x.x) через мобільний інтернет — вони не доходять. */
    @Volatile var wifiNet: android.net.Network? = null
    @JvmStatic fun bind(s: java.net.Socket) { try { wifiNet?.bindSocket(s) } catch (_: Exception) {} }
    @JvmStatic fun bind(s: DatagramSocket) { try { wifiNet?.bindSocket(s) } catch (_: Exception) {} }
    fun ipOf(id: String): String? = loadCache(id)?.first
    fun watchWifi(c: Context) {
        try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val req = android.net.NetworkRequest.Builder().addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build()
            cm.registerNetworkCallback(req, object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: android.net.Network) { wifiNet = n; Shared.log("Wi-Fi мережа знайдена, запити до розеток підуть через неї") }
                override fun onLost(n: android.net.Network) { if (wifiNet == n) wifiNet = null }
            })
        } catch (e: Exception) { Shared.log("Не вдалось стежити за Wi-Fi: $e") }
    }
    private val conn = ConcurrentHashMap<String, Pair<String, Int>>() // id -> ip, версія
    private val scanLock = Any()
    @Volatile private var lastScan = 0L
    val errs = ConcurrentHashMap<String, String>()
    val lastDps = ConcurrentHashMap<String, String>()

    private fun p() = ctx?.getSharedPreferences("tuya_lan", Context.MODE_PRIVATE)

    fun saveKey(id: String, key: String) { if (key.isNotBlank()) p()?.edit()?.putString("lk_$id", key)?.apply() }
    fun hasKey(id: String) = !(p()?.getString("lk_$id", "") ?: "").isNullOrBlank()
    private fun key(id: String) = p()?.getString("lk_$id", "") ?: ""

    private fun loadCache(id: String): Pair<String, Int>? {
        conn[id]?.let { return it }
        val ip = p()?.getString("ip_$id", "") ?: ""
        val v = (p()?.all?.get("ver_$id") as? Number)?.toInt() ?: 0
        if (ip.isNotBlank() && v > 0) { val r = ip to v; conn[id] = r; return r }
        return null
    }

    private fun remember(id: String, ip: String, v: Int) {
        if (conn[id]?.first != ip) dropConn(id)
        conn[id] = ip to v
        p()?.edit()?.putString("ip_$id", ip)?.putInt("ver_$id", v)?.apply()
    }

    // Постійні з'єднання: одне відкрите з'єднання на розетку, щоб команда «вимкнути» йшла миттєво (без нового підключення й узгодження ключів)
    private val live = ConcurrentHashMap<String, TuyaLan>()
    private val locks = ConcurrentHashMap<String, Any>()
    private fun lockOf(id: String) = locks.getOrPut(id) { Any() }
    private fun dropConn(id: String) { live.remove(id)?.close() }
    private fun <T> withConn(id: String, c: Pair<String, Int>, ms: Int, f: (TuyaLan) -> T): T = synchronized(lockOf(id)) {
        val l = live[id] ?: TuyaLan(c.first, id, key(id), c.second, ms).also { live[id] = it }
        try { f(l) } catch (e: Exception) { dropConn(id); throw e }
    }

    val failCnt = ConcurrentHashMap<String, Int>()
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
                withConn(id, c, 3000) { l ->
                    val m = l.query()
                    lastDps[id] = m.toString()
                    val p19 = m["19"]?.toDoubleOrNull()
                    val v23 = m["23"]?.toDoubleOrNull(); val p22 = m["22"]?.toDoubleOrNull()
                    if (p19 != null) Shared.watts[id] = p19 / 10.0
                    else if (p22 != null && v23 != null && v23 in 1500.0..2800.0) Shared.watts[id] = p22 / 10.0
                    // Напруга, струм і лічильник: у розеток двох родин параметри різні
                    val vA = m["23"]?.toDoubleOrNull(); val vB = m["20"]?.toDoubleOrNull()
                    if (vA != null && vA in 1500.0..2800.0) {
                        Shared.volts[id] = vA / 10.0; m["21"]?.toDoubleOrNull()?.let { Shared.amps[id] = it / 1000.0 }; m["20"]?.toDoubleOrNull()?.let { Shared.kwhs[id] = it / 1000.0 }
                    } else if (vB != null && vB in 1500.0..2800.0) {
                        Shared.volts[id] = vB / 10.0; m["18"]?.toDoubleOrNull()?.let { Shared.amps[id] = it / 1000.0 }; m["17"]?.toDoubleOrNull()?.let { Shared.kwhs[id] = it / 1000.0 }
                    }
                    errs.remove(id)
                    m
                }
            } catch (e: Exception) { errs[id] = e.toString(); null }
        }
        var r = tryOnce()
        if (r == null) {
            val n = (failCnt[id] ?: 0) + 1; failCnt[id] = n
            // адресу НЕ забуваємо після збою: слабкий Wi-Fi розетки не означає, що вона змінила IP
            if (loadCache(id) == null) discover(false) else if (n % 3 == 0) discover(false, setOf(id))
            r = tryOnce()
        }
        if (r != null) failCnt.remove(id)
        return r
    }

    /** true — розетка прийняла команду локально. */
    fun setSwitch(id: String, on: Boolean): Boolean {
        if (!hasKey(id)) return false
        for (attempt in 0..2) {
            val c = loadCache(id)
            if (c != null) {
                try {
                    if (withConn(id, c, 2000) { l -> l.setSwitch("1", on) }) return true
                } catch (_: Exception) {}
                dropConn(id)
                if (attempt == 0) continue // старе з'єднання могло протухнути: одразу пробуємо нове
            }
            // сканування мережі тут НЕ запускаємо: воно триває до хвилини і затримало б вимкнення; адресу шукає опит розеток
            Thread.sleep(300)
        }
        return false
    }


    /** Довільний параметр: raw — готове JSON-значення (число, true/false або "рядок"). */
    fun setRaw(id: String, dp: String, raw: String): Boolean {
        if (!hasKey(id)) return false
        val c = loadCache(id) ?: return false
        return try { withConn(id, c, 2500) { l -> l.setRaw(dp, raw) } } catch (_: Exception) { dropConn(id); false }
    }

    /** Таймер у самій розетці (параметр 9, секунди): спрацює навіть без Wi-Fi. 0 — скасувати. */
    fun setCountdown(id: String, sec: Int): Boolean {
        if (!hasKey(id)) return false
        val c = loadCache(id) ?: return false
        return try { withConn(id, c, 1500) { l -> l.setInt("9", sec) } } catch (_: Exception) { false }
    }

    /** Слухаємо оголошення пристроїв (UDP 6666/6667): там є id, IP і версія протоколу. id -> (ip, версія) */
    private fun listenBroadcasts(ms: Long): Map<String, Pair<String, Int>> {
        val res = ConcurrentHashMap<String, Pair<String, Int>>()
        var lock: android.net.wifi.WifiManager.MulticastLock? = null
        try {
            val wm = ctx?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            lock = wm?.createMulticastLock("gg"); lock?.setReferenceCounted(false); lock?.acquire()
        } catch (_: Exception) {}
        val end = System.currentTimeMillis() + ms
        val ths = ArrayList<Thread>()
        for (port in intArrayOf(6667, 6666)) {
            val t = Thread {
                try {
                    DatagramSocket(null).use { ds ->
                        bind(ds); ds.reuseAddress = true; ds.broadcast = true
                        ds.bind(InetSocketAddress(port)); ds.soTimeout = 500
                        val buf = ByteArray(2048)
                        while (System.currentTimeMillis() < end) {
                            try {
                                val pk = DatagramPacket(buf, buf.size); ds.receive(pk)
                                val js = TuyaLan.decryptBroadcast(buf, pk.length) ?: continue
                                val id = Regex("\"gwId\"\\s*:\\s*\"([^\"]+)\"").find(js)?.groupValues?.get(1) ?: continue
                                val ip = Regex("\"ip\"\\s*:\\s*\"([^\"]+)\"").find(js)?.groupValues?.get(1) ?: pk.address.hostAddress ?: continue
                                val v = Regex("\"version\"\\s*:\\s*\"([0-9.]+)\"").find(js)?.groupValues?.get(1)?.replace(".", "")?.toIntOrNull() ?: 0
                                res[id] = ip to v
                            } catch (_: java.net.SocketTimeoutException) {}
                        }
                    }
                } catch (_: Exception) {}
            }
            t.start(); ths.add(t)
        }
        ths.forEach { it.join() }
        try { lock?.release() } catch (_: Exception) {}
        return res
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
    fun discover(force: Boolean, recheck: Set<String> = emptySet()): String {
        synchronized(scanLock) {
            val now = System.currentTimeMillis()
            if (!force && now - lastScan < 60_000) return "щойно сканували"
            lastScan = now
            val prefix = localPrefix() ?: return "немає Wi-Fi мережі"
            val ids = Devices.list(ctx!!).map { it.id }.filter { hasKey(it) && (loadCache(it) == null || it in recheck) }
            if (ids.isEmpty()) return "усі розетки вже знайдені"
            // 1) оголошення пристроїв по UDP: точно знаємо id, IP та версію
            val names = Devices.list(ctx!!).associate { it.id to it.name }
            val heard = listenBroadcasts(9000)
            val lines = ArrayList<String>()
            for (id in ids) heard[id]?.let { (ip, v) ->
                if (v in intArrayOf(33, 34, 35)) { if (loadCache(id)?.first != ip) remember(id, ip, v); lines.add("${names[id]} → $ip (v${v / 10.0}, UDP)") }
            }
            val ids2 = ids.filter { loadCache(it) == null }
            if (ids2.isEmpty()) return "Wi-Fi: знайдено ${ids.size} з ${ids.size}\n" + lines.joinToString("\n")
            val open = java.util.Collections.synchronizedList(ArrayList<String>())
            val pool = Executors.newFixedThreadPool(48)
            for (n in 1..254) pool.execute {
                val ip = prefix + n
                try { Socket().use { bind(it); it.connect(InetSocketAddress(ip, TuyaLan.PORT), 500); open.add(ip) } } catch (_: Exception) {}
            }
            pool.shutdown(); pool.awaitTermination(20, TimeUnit.SECONDS)
            val left = java.util.Collections.synchronizedList(ids2.toMutableList())
            val found = java.util.Collections.synchronizedList(ArrayList<String>(lines))
            val diag = java.util.Collections.synchronizedList(ArrayList<String>())
            val pool2 = Executors.newFixedThreadPool(8)
            for (ip in open) pool2.execute {
                for (id in ArrayList(left)) {
                    if (!left.contains(id)) continue
                    for (v in intArrayOf(35, 34, 33)) {
                        try {
                            TuyaLan(ip, id, key(id), v, 1000).use { l -> l.query() }
                            remember(id, ip, v); left.remove(id)
                            found.add("${Devices.list(ctx!!).firstOrNull { it.id == id }?.name ?: id} → $ip (v${v / 10.0})")
                            break
                        } catch (e: Exception) { if (diag.size < 12) diag.add("$ip ${names[id]} v${v / 10.0}: ${e.javaClass.simpleName}") }
                        Thread.sleep(300)
                    }
                    if (!left.contains(id)) break
                }
            }
            pool2.shutdown(); pool2.awaitTermination(40, TimeUnit.SECONDS)
            return "Wi-Fi: знайдено ${found.size} з ${ids.size}, хостів з портом: ${open.size}" + (if (found.isEmpty()) "" else "\n" + found.joinToString("\n")) + (if (left.isEmpty()) "" else "\nНе знайдено: " + left.joinToString { names[it] ?: it } + "\n" + diag.joinToString("\n"))
        }
    }
}
