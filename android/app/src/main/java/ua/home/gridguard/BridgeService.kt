package ua.home.gridguard

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import java.net.URL
import java.net.HttpURLConnection
import java.net.NetworkInterface
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.concurrent.thread

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BridgeService : Service() {

    private val SVC = UUID.fromString("53300000-0023-4bd4-bbd5-a6920e4c5653")
    private val WCH = UUID.fromString("53300001-0023-4bd4-bbd5-a6920e4c5653")
    private val NCH = UUID.fromString("53300005-0023-4bd4-bbd5-a6920e4c5653")
    private val CCC = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val h = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var wChar: BluetoothGattCharacteristic? = null
    private var ready = false
    private val rx = ByteArrayOutputStream()
    private var waiting = false
    private var sentAt = 0L
    private var fails = 0
    private var wake: PowerManager.WakeLock? = null

    private var mac = "E8:88:6C:53:13:21"
    private var tuya: Tuya? = null
    private var autoCut = true
    private var restoreWaitMin = 5

    private enum class Grid { UNKNOWN, OK, LOST }
    private var grid = Grid.UNKNOWN
    private var lowCnt = 0
    private var highCnt = 0
    private var cutByApp = false
    @Volatile private var lossPubAt = 0L
    private val wasOn = HashSet<String>()      // що було ввімкнено перед вимкненням — його і вмикаємо назад
    private val cutOk = HashSet<String>()      // що вже вимкнули в цьому відключенні
    private var cutUntil = 0L                  // кінець відключення за графіком (мс)
    private var preCutFor = 0L                 // початок відключення, для якого вже вимикали наперед
    private var lastSched = 0L
    private val restoreJobs = ArrayList<Runnable>()
    private var lastNotif = 0L
    private var tickN = 0
    private var curStart = 25201
    private var curQty = 7
    private var pLoad = 0
    private var loadPct = 0
    private var loadA = 0.0
    private var gridA = 0.0
    private var aggMin = 0L
    private var aggN = 0
    private var gSum = 0.0; private var bSum = 0.0; private var pSum = 0.0; private var socSum = 0.0
    private val pending = ArrayList<JSONArray>()
    private var lastPub = 0L
    private var topic = ""
    private var capWh = 5300.0
    private lateinit var db: Db
    private val sOn = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val sNext = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val dbgAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val devBusy = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private var sampAt = 0L
    private var skMin = 0L
    private val skSum = HashMap<String, Double>()
    private var skN = 0
    private val sBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private var sAt = 0L
    private var server: HubServer? = null
    @Volatile private var cmdRun = false
    private var cmdStarted = false
    private var loadLevel = 0
    private var lvlAt = 0L
    private var lastUpd = 0L
    private var lastRawLog = 0L
    private var lastEnf = 0L
    private var lastArm = 0L
    // --- сторож зв'язку з інвертором: без даних від нього сервер не бачить, що світло зникло
    private var lastDataAt = 0L
    private var startedAt = 0L
    private var lastKick = 0L
    private var noDataAlerted = false
    // --- сесія зарядки
    private var chOn = false; private var chT0 = 0L; private var chT1 = 0L; private var chS0 = 0.0; private var chV0 = 0.0
    private var chWh = 0.0; private var chUah = 0.0; private var chLast = 0L; private var chIdle = 0L; private var chSave = 0L
    private fun price(nowMs: Long): Double {
        val p = getSharedPreferences("cfg", MODE_PRIVATE)
        val day = p.getString("tar", "4.32")!!.replace(',', '.').toDoubleOrNull() ?: 4.32
        val night = p.getString("tarn", "")!!.replace(',', '.').toDoubleOrNull()
        val hr = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }.get(java.util.Calendar.HOUR_OF_DAY)
        return if (night != null && (hr >= 23 || hr < 7)) night else day
    }
    private var dayKey = 0; private var dayWh = 0.0; private var dayUah = 0.0
    private fun trackDay(nowMs: Long, dt: Double, chW: Int) {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
        val k = cal.get(java.util.Calendar.YEAR) * 1000 + cal.get(java.util.Calendar.DAY_OF_YEAR)
        if (dayKey == 0) {
            val sv = getSharedPreferences("cfg", MODE_PRIVATE).getString("day", null)?.split("|")
            if (sv != null && sv.size >= 3 && sv[0].toIntOrNull() == k) { dayWh = sv[1].toDoubleOrNull() ?: 0.0; dayUah = sv[2].toDoubleOrNull() ?: 0.0 }
            dayKey = k
        }
        if (k != dayKey) { dayKey = k; dayWh = 0.0; dayUah = 0.0 }
        if (grid != Grid.OK || dt <= 0) return
        val homeW = maxOf(Shared.live?.pLoad ?: 0, Shared.socks.sumOf { it.w ?: 0.0 }.toInt())
        val e = (homeW + chW) * dt / 3600.0
        dayWh += e; dayUah += e / 1000.0 * price(nowMs)
        Shared.dayWh = dayWh; Shared.dayUah = dayUah; Shared.tariff = price(nowMs)
    }
    private fun trackCharge(nowMs: Long, batt: Double) {
        val w = if (grid == Grid.OK) Shared.chargeW else 0
        val dt = if (chLast == 0L) 0.0 else ((nowMs - chLast) / 1000.0).coerceIn(0.0, 60.0)
        chLast = nowMs
        trackDay(nowMs, dt, w)
        if (w > 50) {
            if (!chOn) { chOn = true; chT0 = nowMs / 1000; chS0 = Shared.soc; chV0 = batt; chWh = 0.0; chUah = 0.0 }
            chIdle = 0
            val e = w * dt / 3600.0
            chWh += e; chUah += e / 1000.0 * price(nowMs)
            chT1 = nowMs / 1000
        } else if (chOn) {
            chIdle += dt.toLong()
            if (chIdle > 180 || grid == Grid.LOST) { chOn = false }
        }
        if (chT0 > 0) {
            Shared.chSess = Shared.ChSess(chOn, chT0, chT1, chS0, Shared.soc, chV0, batt, chWh, chUah)
            if (nowMs - chSave > 15_000) {
                chSave = nowMs
                getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("day", "$dayKey|$dayWh|$dayUah").putString("chs", "$chOn|$chT0|$chT1|$chS0|$chV0|$chWh|$chUah").apply()
            }
        }
    }

    private val cdCleared = HashSet<String>()
    private val cdOn = HashSet<String>()           // розетки, де ми поставили таймер
    private val cloudWanted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var cloudBatchAt = 0L
    /** Раз на 3 хв одним запитом питаємо хмару про всі розетки, що мовчать по Wi-Fi понад 90 с. */
    private fun cloudBatch() {
        val nowC = System.currentTimeMillis()
        if (nowC - cloudBatchAt < 180_000L || cloudWanted.isEmpty()) return
        val tu = tuya ?: return
        cloudBatchAt = nowC
        val ids = cloudWanted.filter { (failSince[it] ?: nowC) < nowC - 90_000L }
        cloudWanted.clear()
        if (ids.isEmpty()) return
        thread {
            val m = tu.cloudStatusMany(ids)
            for ((id, on) in m) { cloudOn[id] = on; if (sOn[id] == null) sOn[id] = on }
            Shared.log("Хмара Tuya: стан ${m.size} з ${ids.size} розеток, всього запитів ${tu.cloudCalls}")
        }
    }
    private val enfAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Осушувач: ручне ввімкнення під час відключення дозволене (id → початок відключення). */
    private val manualHold get() = Dehu.manualHold
    private val manualOk = setOf("bf4ffa26cf268e7fabyum7")
    private val cloudAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val cloudOn = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val failSince = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val failAlerted = HashSet<String>()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TuyaLocal.ctx = applicationContext
        TuyaLocal.watchWifi(applicationContext)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("main", "GridGuard", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("alert", "Світло", NotificationManager.IMPORTANCE_HIGH))
        val snd = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build()
        val alm = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()
        nm.createNotificationChannel(NotificationChannel("load1", "Споживання > 400 Вт", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null); enableVibration(false) })
        nm.createNotificationChannel(NotificationChannel("load2", "Споживання > 1 кВт", NotificationManager.IMPORTANCE_HIGH).apply { setSound(android.provider.Settings.System.DEFAULT_NOTIFICATION_URI, snd) })
        nm.createNotificationChannel(NotificationChannel("load3", "ТРИВОГА > 2 кВт", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI, alm); enableVibration(true); vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
        })
        val n = notif("Запуск…", "main")
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
        if (!Shared.stationAllowed()) {
            getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putString("mode", "view").putBoolean("run", false).apply()
            stopSelf(); return
        }
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gridguard:ble").also { it.acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Shared.stationAllowed()) { stopSelf(); return START_NOT_STICKY }
        val p = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        mac = p.getString("mac", mac)!!.trim().uppercase()
        autoCut = p.getBoolean("autocut", true)
        cutByApp = p.getBoolean("cutbyapp", false); cutUntil = p.getLong("cutuntil", 0); preCutFor = p.getLong("precutfor", 0)
        synchronized(wasOn) { wasOn.clear(); wasOn.addAll(p.getStringSet("wason", emptySet()) ?: emptySet()) }
        db = Db.get(this)
        try {
            val sv = getSharedPreferences("cfg", MODE_PRIVATE).getString("chs", null)?.split("|")
            if (sv != null && sv.size >= 7) { chT0 = sv[1].toLong(); chT1 = sv[2].toLong(); chS0 = sv[3].toDouble(); chV0 = sv[4].toDouble(); chWh = sv[5].toDouble(); chUah = sv[6].toDouble() }
        } catch (_: Exception) {}
        try { db.dedupe() } catch (_: Exception) {}
        capWh = Shared.capOf(p.getString("cap", "5300"))
        topic = p.getString("topic", "") ?: ""
        if (topic.isBlank()) {
            val ch = "abcdefghijklmnopqrstuvwxyz0123456789"
            topic = "gg" + (1..12).map { ch[java.security.SecureRandom().nextInt(ch.length)] }.joinToString("")
            p.edit().putString("topic", topic).apply()
        }
        Schedule.refresh()
        val id = p.getString("tid", "")!!.trim()
        val sec = p.getString("tsec", "")!!.trim()
        tuya = if (id.isNotEmpty() && sec.isNotEmpty()) Tuya(id, sec) else null
        App.ctx = applicationContext; Journal.init(applicationContext)
        Shared.log("Старт. Tuya: " + (if (tuya != null) "є ключі" else "НЕМАЄ ключів") + ", автовимкнення: " + autoCut)
        h.removeCallbacksAndMessages(null)
        server?.stop()
        server = HubServer(topic, { stateJson() }, { id, on -> runCmd(id, on) }, { route, ps -> extraRoute(route, ps) }).also { it.start() }
        startCmdListener()
        connect()
        h.postDelayed(tick, 1000)
        return START_STICKY
    }

    override fun onDestroy() {
        cmdRun = false; cmdStarted = false
        server?.stop()
        h.removeCallbacksAndMessages(null)
        try { gatt?.close() } catch (_: Exception) {}
        try { wake?.release() } catch (_: Exception) {}
        Shared.status = "Зупинено"
        super.onDestroy()
    }

    private fun notif(text: String, ch: String): Notification =
        Notification.Builder(this, ch)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("GridGuard")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .build()

    private fun setStatus(s: String) {
        Shared.status = s
        val now = System.currentTimeMillis()
        if (now - lastNotif > 5000) {
            lastNotif = now
            val devs = Devices.list(this); val on = devs.count { sOn[it.id] != null }
            val head = "Розеток на зв'язку: $on з ${devs.size}\n"
            getSystemService(NotificationManager::class.java).notify(1, Notification.Builder(this, "main")
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("GridGuard · розеток $on/${devs.size}")
                .setContentText(s.lineSequence().firstOrNull() ?: s).setStyle(Notification.BigTextStyle().bigText(head + s)).setOnlyAlertOnce(true).build())
        }
    }

    private fun alert(text: String) {
        getSystemService(NotificationManager::class.java).notify(2, notif(text, "alert"))
    }

    // ---------------- Bluetooth ----------------

    private fun connect() {
        ready = false
        waiting = false
        rx.reset()
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
        try {
            val ad = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (ad == null || !ad.isEnabled) {
                setStatus("Bluetooth вимкнено")
                h.postDelayed({ connect() }, 5000)
                return
            }
            setStatus("Підключаюсь до модуля…")
            val dev = ad.getRemoteDevice(mac)
            gatt = dev.connectGatt(this, false, cb, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            Shared.log("BLE помилка: " + e.message)
            h.postDelayed({ connect() }, 5000)
        }
    }

    private fun reconnectLater(msg: String) {
        Shared.log(msg)
        ready = false
        waiting = false
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
        setStatus("Немає зв'язку з модулем (Bluetooth)")
        h.postDelayed({ connect() }, 3000)
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                h.post { Shared.log("Bluetooth з'єднано"); h.postDelayed({ try { g.discoverServices() } catch (_: Exception) {} }, 600) }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                h.post { if (g === gatt) reconnectLater("Bluetooth розірвано (код $status)") }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            h.post {
                val s = g.getService(SVC)
                val w = s?.getCharacteristic(WCH)
                val n = s?.getCharacteristic(NCH)
                if (w == null || n == null) {
                    reconnectLater("Не знайдено потрібні канали модуля")
                    return@post
                }
                wChar = w
                g.setCharacteristicNotification(n, true)
                val d = n.getDescriptor(CCC)
                if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                else { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            h.post { ready = true; fails = 0; Shared.log("Канал відкрито, читаю дані") }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            h.post { onChunk(value) }
        }

        @Deprecated("old API")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) { val v = c.value ?: return; h.post { onChunk(v) } }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            try { watchInverter() } catch (e: Exception) { Shared.log("сторож: " + e.message) }
            try { poll() } catch (e: Exception) { Shared.log("poll: " + e.message) }
            try { pollSocks() } catch (e: Exception) { Shared.log("розетки: " + e.message) }
            try { scheduleCheck(System.currentTimeMillis()) } catch (e: Exception) { Shared.log("графік: " + e.message) }
            h.postDelayed(this, 1000)
        }
    }

    /** Якщо від інвертора 40 с немає даних — перепідключаємо Bluetooth (навіть якщо з'єднання «зависло» без помилки).
     *  Якщо даних немає 2 хв — сповіщення: у цей час сервер не помітить, що світло зникло. */
    private fun watchInverter() {
        val now = System.currentTimeMillis()
        if (startedAt == 0L) startedAt = now
        val since = if (lastDataAt > 0) lastDataAt else startedAt
        if (now - since > 40_000 && now - lastKick > 40_000) {
            lastKick = now
            reconnectLater("Від інвертора ${(now - since) / 1000} с немає даних — перепідключаю Bluetooth")
        }
        if (now - since > 120_000 && !noDataAlerted) {
            noDataAlerted = true
            alert("Сервер не бачить інвертор — зникнення світла зараз не помітить")
            val tp = topic
            thread { Net.publish("$tp-alerts", "Сервер ${(now - since) / 60000} хв не отримує даних від інвертора (Bluetooth). Поки так — він не помітить, що світло зникло, і не вимкне розетки.", "GridGuard", "high") }
        }
    }

    private fun poll() {
        if (!ready) return
        val now = System.currentTimeMillis()
        if (waiting && now - sentAt > 2500) {
            waiting = false
            rx.reset()
            fails++
            if (fails >= 6) { reconnectLater("Модуль не відповідає — перепідключаюсь"); return }
        }
        if (waiting) return
        val g = gatt ?: return
        val w = wChar ?: return
        val useB = (tickN++ % 3 == 2)
        curStart = if (useB) 25211 else 25201
        curQty = if (useB) 6 else 7
        val req = Modbus.readRequest(4, curStart, curQty)
        waiting = true
        sentAt = now
        rx.reset()
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(w, req, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == 0
        } else {
            w.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            w.value = req
            g.writeCharacteristic(w)
        }
        if (!ok) { waiting = false; fails++ }
    }

    private fun onChunk(v: ByteArray) {
        rx.write(v)
        val buf = rx.toByteArray()
        if (buf.size > 80) { rx.reset(); waiting = false; return }
        val regs = try { Modbus.parse(buf, 4, curQty) } catch (e: Exception) {
            rx.reset(); waiting = false; fails++; return
        } ?: return
        rx.reset()
        waiting = false
        fails = 0
        lastDataAt = System.currentTimeMillis()
        if (noDataAlerted) { noDataAlerted = false; Shared.log("Зв'язок з інвертором відновлено"); val tp = topic; thread { Net.publish("$tp-alerts", "Сервер знову бачить інвертор", "GridGuard", "default") } }
        if (curStart == 25201) onSample(regs[0], regs[4] / 10.0, regs[5] / 10.0, regs[6] / 10.0)
        else {
            gridA = regs[0] / 10.0; loadA = regs[1] / 10.0
            val pinv = regs[2].toShort().toInt()
            Shared.chargeW = if (pinv < 0) -pinv else 0
            pLoad = if (regs[4] > 20000) 0 else regs[4]
            loadPct = if (regs[5] > 200) 0 else regs[5]
            // Від мережі інвертор часто не рахує потужність навантаження (0 Вт) — тоді беремо струм навантаження × напругу.
            var est = false
            if (pLoad == 0 && loadA >= 0.3) {
                val l = Shared.live
                val u = if (l != null) (if (l.inv > 150) l.inv else l.grid) else 220.0
                pLoad = (loadA * u).toInt(); est = true
            }
            // У байпасі інвертор не рахує дім зовсім: оцінка = (струм мережі × напруга) − потужність зарядки батареї.
            if (pLoad == 0 && Shared.gridOk != false) {
                val gv = Shared.live?.grid ?: 0.0
                if (gridA >= 0.3 && gv > 150) { pLoad = (gridA * gv - Shared.chargeW).toInt().coerceAtLeast(0); est = true }
            }
            if (System.currentTimeMillis() - lastRawLog > 20_000) {
                lastRawLog = System.currentTimeMillis()
                Shared.log("Регістри: мережа ${regs[0] / 10.0} А, навантаження ${regs[1] / 10.0} А, інв ${regs[2].toShort()} Вт, мережа ${regs[3].toShort()} Вт, навант ${regs[4]} Вт, ${regs[5]}%" + (if (est) " → оцінка ${pLoad} Вт" else ""))
            }
        }
    }

    // ---------------- Логіка мережі ----------------

    private fun onSample(workState: Int, batt: Double, inv: Double, gridV: Double) {
        val names = mapOf(0 to "PowerOn", 1 to "SelfTest", 2 to "OffGrid", 3 to "Grid-Tie", 4 to "Bypass", 5 to "Stop", 6 to "Grid Charging")
        val gname = when (grid) { Grid.OK -> "світло є"; Grid.LOST -> "СВІТЛА НЕМАЄ"; else -> "визначаю" }
        setStatus("Мережа ${"%.1f".format(gridV)} V — $gname\nРежим: ${names[workState] ?: workState}\nАкумулятор ${"%.1f".format(batt)} V, інвертор ${"%.1f".format(inv)} V" + (if (Shared.sockUp.isNotEmpty()) "\nРозетки на зв'язку: ${Shared.sockUp}" else "") + (if (Shared.pubAt > 0) "\nУ хмару: ${if (Shared.pubOk) "ok" else "ПОМИЛКА"} о ${java.text.SimpleDateFormat("HH:mm").format(java.util.Date(Shared.pubAt))}" else ""))

        // Захист від сміття: якщо акумулятор «0 В», дані не вважаємо справжніми.
        if (batt < 8.0) return

        val nowMs = System.currentTimeMillis()
        Shared.live = Shared.Live(nowMs / 1000, workState, batt, inv, gridV, pLoad, loadPct, loadA, gridA)
        var raw = Shared.socFromV(batt)
        // Зарядка закінчилась (світло є, струм зарядки майже нуль, напруга вже висока) — акумулятор повний, навіть якщо інвертор «добиває» лише до ~24,0 В.
        val full = grid == Grid.OK && batt >= 23.9 && Math.abs(Shared.chargeW) <= 80
        if (full) raw = 100.0
        val a = if (full) 0.2 else 0.06
        Shared.soc = if (Shared.soc < 0) raw else Shared.soc * (1 - a) + raw * a
        Shared.loadAvg = if (Shared.loadAvg <= 0) pLoad.toDouble() else Shared.loadAvg * 0.95 + pLoad * 0.05
        aggregate(nowMs, gridV, batt)
        Telemetry.add(when (grid) { Grid.OK -> 'O'; Grid.LOST -> 'L'; else -> 'U' }, gridV, batt, inv, pLoad, loadA, gridA, Shared.chargeW, Shared.soc)
        try { trackCharge(nowMs, batt) } catch (_: Exception) {}
        checkLoad()

        if (gridV < 150.0) { lowCnt++; highCnt = 0 }
        else if (gridV >= 180.0) { highCnt++; lowCnt = 0 }
        else { lowCnt = 0; highCnt = 0 }

        if (grid == Grid.UNKNOWN && highCnt >= 3) { grid = Grid.OK; Shared.gridOk = true; Shared.log("Світло є (${"%.0f".format(gridV)} V)") }
        if (grid != Grid.LOST && lowCnt >= 2) { grid = Grid.LOST; onLost() }
        else if (grid == Grid.LOST && highCnt >= 10) { grid = Grid.OK; onRestored() }
    }

    private fun aggregate(nowMs: Long, g: Double, b: Double) {
        val min = nowMs / 60000
        if (aggMin != min) {
            if (aggN > 0) {
                val ts = aggMin * 60
                val row = JSONArray().put(ts).put(Math.round(gSum / aggN * 10) / 10.0).put(Math.round(bSum / aggN * 100) / 100.0)
                    .put(Math.round(pSum / aggN)).put(if (gSum / aggN >= 150) 1 else 0).put(Math.round(socSum / aggN * 10) / 10.0)
                try { db.addMinute(ts, gSum / aggN, bSum / aggN, pSum / aggN, gSum / aggN >= 150, socSum / aggN) } catch (e: Exception) { Shared.log("БД: " + e.message) }
                pending.add(row)
                while (pending.size > 40) pending.removeAt(0)
            }
            aggMin = min; aggN = 0; gSum = 0.0; bSum = 0.0; pSum = 0.0; socSum = 0.0
        }
        aggN++; gSum += g; bSum += b; pSum += pLoad; socSum += Shared.soc
        if (nowMs - lastPub > 20 * 60_000L && pending.isNotEmpty()) publish()
    }

    private fun localIp(): String {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) for (a in ni.inetAddresses) {
                val ip = a.hostAddress ?: continue
                if (!a.isLoopbackAddress && a is java.net.Inet4Address && a.isSiteLocalAddress) return ip
            }
        } catch (_: Exception) {}
        return ""
    }

    /** Адреса сервера в Tailscale (100.64.0.0/10), якщо Tailscale увімкнено на цьому телефоні. */
    private fun tsIp(): String {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) for (a in ni.inetAddresses) {
                if (a !is java.net.Inet4Address) continue
                val b = a.address
                if ((b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64) return a.hostAddress ?: ""
            }
        } catch (_: Exception) {}
        return ""
    }

    private fun buildSocks(): JSONArray {
        val arr = JSONArray()
        for (d in Devices.list(this)) {
            val o = JSONObject()
            o.put("i", d.id); o.put("n", d.name); o.put("c", d.cut)
            val st = sOn[d.id]
            o.put("s", if (st == null) -1 else if (st) 1 else 0)
            val w = Shared.watts[d.id]
            if (w != null && st == true) o.put("w", Math.round(w * 10) / 10.0)
            Shared.volts[d.id]?.let { o.put("v", Math.round(it * 10) / 10.0) }
            if (st == true) Shared.amps[d.id]?.let { o.put("a", Math.round(it * 1000) / 1000.0) }
            Shared.kwhs[d.id]?.let { o.put("k", Math.round(it * 100) / 100.0) }
            arr.put(o)
        }
        return arr
    }

    private fun baseJson(): JSONObject? {
        val live = Shared.live ?: return null
        val o = JSONObject()
        o.put("t", live.ts); o.put("g", live.grid); o.put("b", live.batt)
        o.put("soc", Math.round(Shared.soc * 10) / 10.0); o.put("p", live.pLoad)
        o.put("left", Shared.leftMinutes(Shared.soc, Shared.loadAvg, capWh))
        o.put("ok", Shared.gridOk != false); o.put("o", Shared.outageStart); o.put("ok0", Shared.okSince); o.put("lp", live.loadPct)
        o.put("socks", buildSocks()); o.put("dh", Dehu.state()); o.put("cw", Shared.chargeW); Shared.chSess?.let { cs -> o.put("ch", JSONObject().put("a", cs.active).put("t0", cs.t0).put("t1", cs.t1).put("s0", cs.s0).put("s1", cs.s1).put("v0", cs.v0).put("v1", cs.v1).put("wh", cs.wh).put("uah", cs.uah)) }; o.put("wf", Shared.wifiInfo); o.put("ip", localIp()); o.put("tip", tsIp()); o.put("tar", price(System.currentTimeMillis())); o.put("dwh", Math.round(dayWh)); o.put("duah", Math.round(dayUah * 100) / 100.0)
        o.put("ver", Updater.version(this)); o.put("us", Updater.stage); o.put("up", Updater.pct)
        return o
    }

    private fun stateJson(): JSONObject = baseJson() ?: JSONObject().put("err", "нема даних")

    private fun publish() {
        lastPub = System.currentTimeMillis()
        val o = baseJson() ?: return
        val rows = JSONArray(); for (r in pending) rows.put(r)
        o.put("rows", rows)
        val ev = JSONArray()
        for (e in db.events(System.currentTimeMillis() / 1000 - 3 * 86400)) ev.put(JSONArray().put(e[0]).put(e[1]))
        o.put("ev", ev)
        val body = o.toString()
        val t = topic
        pending.clear()
        thread { val err = Net.publish(t, body); Shared.pubOk = (err == null); Shared.pubAt = System.currentTimeMillis(); if (err != null) Shared.log("Дружині: $err") }
    }

    // ---------------- Розетки: опит по Wi-Fi, команди від інших телефонів ----------------

    private var wfAt = 0L; private var wfLast = ""; private var wfLogAt = 0L
    /** Раз на хвилину: на якому діапазоні сервер, який сигнал, чи видно роутер, скільки розеток на зв'язку. */
    private var routerProbed = false
    private var ipLogAt = 0L
    /** Одноразово: дивимось, що за роутер (сторінка входу), і пишемо в журнал — лише читання, нічого не змінюємо. */
    private fun probeRouter(gw: String) {
        for (u in listOf("http://$gw/", "https://$gw/")) {
            try {
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                if (c is javax.net.ssl.HttpsURLConnection) { c.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                    val tm = object : javax.net.ssl.X509TrustManager { override fun checkClientTrusted(a: Array<java.security.cert.X509Certificate>?, s: String?) {} ; override fun checkServerTrusted(a: Array<java.security.cert.X509Certificate>?, s: String?) {} ; override fun getAcceptedIssuers() = arrayOf<java.security.cert.X509Certificate>() }
                    val sc = javax.net.ssl.SSLContext.getInstance("TLS"); sc.init(null, arrayOf(tm), null); c.sslSocketFactory = sc.socketFactory }
                c.connectTimeout = 3000; c.readTimeout = 3000; c.instanceFollowRedirects = true
                val code = c.responseCode
                val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(6000) } ?: ""
                val title = Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE).find(txt)?.groupValues?.get(1) ?: ""
                val model = Regex("(Archer\\s?[A-Z]?\\d+\\w*|TL-[A-Z]+\\d+\\w*|Deco\\s?\\w+|[A-Z]{2,4}-?\\d{3,5}\\w*)").findAll(txt).map { it.value }.distinct().take(6).joinToString(", ")
                val server = c.getHeaderField("Server") ?: ""
                Shared.log("Роутер $u: код $code, title «$title», server «$server», схоже на модель: $model")
                Shared.log("Роутер початок сторінки: " + txt.replace(Regex("\\s+"), " ").take(300))
                return
            } catch (e: Exception) { Shared.log("Роутер $u: $e") }
        }
    }

    private fun wifiCheck(now: Long) {
        if (now - wfAt < 60_000) return
        wfAt = now
        thread {
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                @Suppress("DEPRECATION") val ci = wm.connectionInfo
                @Suppress("DEPRECATION") val gwInt = wm.dhcpInfo?.gateway ?: 0
                val gw = if (gwInt != 0) String.format("%d.%d.%d.%d", gwInt and 255, gwInt shr 8 and 255, gwInt shr 16 and 255, gwInt shr 24 and 255) else ""
                val fq = ci?.frequency ?: 0
                val band = if (fq in 2400..2500) "2,4 ГГц" else if (fq > 4900) "5 ГГц" else "?"
                val ch = if (fq in 2412..2484) (fq - 2407) / 5 else if (fq > 5000) (fq - 5000) / 5 else 0
                val rssi = ci?.rssi ?: 0
                var gwOk = false
                if (gw.isNotEmpty()) gwOk = try { java.net.InetAddress.getByName(gw).isReachable(1500) } catch (_: Exception) { false }
                val devs = Devices.list(this).filter { TuyaLocal.hasKey(it.id) }
                val up = devs.count { sOn[it.id] != null }
                val txt = "Wi-Fi сервера: $band, канал $ch, $rssi дБм, роутер ${if (gwOk) "відповідає" else "НЕ відповідає"}, розеток на зв'язку $up з ${devs.size}"
                Shared.wifiInfo = txt; Shared.routerGw = gw
                if (System.currentTimeMillis() - ipLogAt > 600_000L) { ipLogAt = System.currentTimeMillis()
                    Shared.log("IP розеток: " + Devices.list(this).joinToString("; ") { it.name + " " + (TuyaLocal.ipOf(it.id) ?: "немає") }) }
                if (gw.isNotEmpty() && gwOk && !routerProbed) { routerProbed = true; probeRouter(gw) }
                val key = "$band$gwOk$up"
                if (key != wfLast || System.currentTimeMillis() - wfLogAt > 600_000L) { wfLast = key; wfLogAt = System.currentTimeMillis(); Shared.log(txt) }
            } catch (e: Exception) { Shared.log("перевірка Wi-Fi: $e") }
        }
    }

    private fun pollSocks() {
        val now = System.currentTimeMillis()
        if (now - sAt < 3000) return
        sAt = now
        wifiCheck(now)
        // хмару Tuya для стану НЕ питаємо: ліміти йдуть у нуль (рішення користувача 22.12)
        for (d in Devices.list(this)) {
            if (!TuyaLocal.hasKey(d.id)) continue
            if ((sNext[d.id] ?: 0L) > now) continue
            if (devBusy.putIfAbsent(d.id, true) != null) continue
            thread {
                try {
                    val m = TuyaLocal.dps(d.id)
                    val on = m?.get("1") ?: m?.get("switch_1")
                    Journal.sock(d.id, d.name, on != null)
                    if (on == null) {
                        sNext[d.id] = System.currentTimeMillis() + 30_000; sOn.remove(d.id)
                        val fs = failSince.getOrPut(d.id) { System.currentTimeMillis() }
                        if (System.currentTimeMillis() - fs > 5 * 60_000L && failAlerted.add(d.id)) {
                            alert("Немає зв'язку з розеткою: ${d.name}")
                            val tp = topic
                            // ntfy має денний ліміт повідомлень з однієї адреси: про обриви розеток шлемо не частіше разу на 3 години
                            if (System.currentTimeMillis() - lossPubAt > 3 * 3600_000L) { lossPubAt = System.currentTimeMillis(); thread { Net.publish("$tp-alerts", "Немає зв'язку з розеткою: ${d.name} (і, можливо, іншими). Працює за таймером у розетці.", "GridGuard", "high") } }
                        }
                        cloudWanted.add(d.id)
                        if (cloudOn[d.id] != null && sOn[d.id] == null) sOn[d.id] = cloudOn[d.id]!!
                        if (System.currentTimeMillis() - (dbgAt[d.id] ?: 0L) > 120_000) { dbgAt[d.id] = System.currentTimeMillis(); Shared.log("Розетка ${d.name}: немає відповіді (${TuyaLocal.errs[d.id] ?: "немає IP"})") }
                    } else {
                        sOn[d.id] = (on == "true")
                        cloudOn.remove(d.id)
                        failSince.remove(d.id)
                        failAlerted.remove(d.id)
                        if ((dbgAt["d" + d.id] ?: 0L) == 0L) { dbgAt["d" + d.id] = 1L; Shared.log("DPS ${d.name}: ${TuyaLocal.lastDps[d.id]}") }
                    }
                } catch (e: Exception) { Shared.log("опит ${d.name}: " + e) }
                devBusy.remove(d.id)
            }
        }
        Shared.socks = Devices.list(this).map { Shared.Sock(it.id, it.name, sOn[it.id], if (sOn[it.id] == true) Shared.watts[it.id] else null, it.cut, Shared.volts[it.id], if (sOn[it.id] == true) Shared.amps[it.id] else null, Shared.kwhs[it.id]) }
        run { val ds = Devices.list(this); Shared.sockUp = "${ds.count { sOn[it.id] != null }} з ${ds.size}" }
        Shared.socksAt = now
        sampleSocks(now)
    }

    /** Кожні 3 с кладемо потужності в кільце, раз на хвилину пишемо середнє в базу. */
    private fun sampleSocks(now: Long) {
        if (now - sampAt < 3000) return
        sampAt = now
        val devs = Devices.list(this)
        val w = DoubleArray(devs.size) { i -> val id = devs[i].id; if (sOn[id] == true) (Shared.watts[id] ?: 0.0) else 0.0 }
        val chg = Shared.chargeW; val inv = Shared.live?.pLoad ?: 0
        synchronized(Shared.ring) { Shared.ring.add(Shared.Sample(now / 1000, w, chg, inv)); while (Shared.ring.size > 1200) Shared.ring.removeAt(0) }
        val min = now / 60000
        if (skMin != min) { flushSk(); skMin = min }
        for (i in devs.indices) skSum[devs[i].id] = (skSum[devs[i].id] ?: 0.0) + w[i]
        skSum["_chg"] = (skSum["_chg"] ?: 0.0) + chg
        skSum["_inv"] = (skSum["_inv"] ?: 0.0) + inv
        skN++
    }

    private fun flushSk() {
        if (skN > 0) { val ts = skMin * 60; try { for ((id, s) in skSum) db.addSkMinute(ts, id, s / skN) } catch (_: Exception) {} }
        skSum.clear(); skN = 0
    }

    private fun extraRoute(route: String, ps: Map<String, String>): JSONObject? = try {
        if (route == "/log") JSONObject().put("log", Shared.logText())
        else if (route == "/live") PowerData.toJson(PowerData.live(this, (ps["n"]?.toIntOrNull() ?: 200).coerceIn(10, 1200)))
        else PowerData.toJson(PowerData.hist(this, ps["f"]!!.toLong(), ps["t"]!!.toLong(), (ps["s"]!!.toLong()).coerceAtLeast(60)))
    } catch (_: Exception) { null }

    /** Команда від іншого телефону: тільки по Wi-Fi, хмару Tuya не чіпаємо. */
    private fun runCmd(id: String, on: Boolean): String {
        if (id == "refresh") return "ok"
        if (id == "log") {
            val t = topic
            thread {
                val sb = StringBuilder()
                for (l in Shared.logText().split("\n")) { if (sb.toString().toByteArray().size + l.toByteArray().size > 3700) break; sb.append(l).append("\n") }
                Net.publish("$t-log", sb.toString())
            }
            return "ok"
        }
        if (id == "dump") {
            val t = topic
            thread {
                val now = System.currentTimeMillis() / 1000
                val evs = Db.get(this).events(now - 10 * 86400).filter { it[1] > it[0] + 600 }.takeLast(3)
                for (ev in evs) {
                    val rows = Db.get(this).minutes(ev[0] - 900, ev[1] + 900)
                    val sb = StringBuilder("ВІДКЛЮЧЕННЯ ${ev[0]}..${ev[1]} (${(ev[1] - ev[0]) / 60} хв), рядки: хв від початку,V,Вт,мережа\n")
                    var k = 0
                    for (r in rows) { if (k++ % 5 != 0) continue; val line = "${((r[0] - ev[0]) / 60).toInt()},${"%.2f".format(r[1])},${r[2].toInt()},${r[3].toInt()}\n"; if (sb.length + line.length > 3700) break; sb.append(line) }
                    Net.publish("$t-log", sb.toString())
                    Thread.sleep(1500)
                }
                if (evs.isEmpty()) Net.publish("$t-log", "Довгих відключень у базі немає")
            }
            return "ok"
        }
        if (id == "upd") { thread { Updater.check(applicationContext, true) }; return "Сервер перевіряє оновлення" }
        if (id.startsWith("dp|")) { val p = id.split("|", limit = 3); if (p.size == 3) { val r = Dehu.cmd(p[1], p[2]); if (p[1] == "1") sOn[Dehu.ID] = (p[2] == "true"); return r } }
        if (id == "seq") { Devices.planRestore(this, 0); return "ok" }
        val ids = if (id == "all") Devices.list(this).filter { it.cut }.map { it.id } else listOf(id)
        var bad = 0
        for (x in ids) {
            val name = Devices.list(this).firstOrNull { it.id == x }?.name ?: x
            if (TuyaLocal.setSwitch(x, on)) { sOn[x] = on; sNext.remove(x); if (x == Dehu.ID) Dehu.mark(on); Shared.log("З телефону: $name → " + (if (on) "увімкнено" else "вимкнено")) }
            else { bad++; Shared.log("З телефону: $name не відповідає по Wi-Fi") }
        }
        return if (bad == 0) "ok" else "не відповідає по Wi-Fi: $bad"
    }

    private fun startCmdListener() {
        if (cmdStarted) return
        cmdStarted = true; cmdRun = true
        thread {
            val seen = ArrayList<String>()
            var backoff = 5000L
            while (cmdRun) {
                try {
                    val c = URL("https://ntfy.sh/$topic-cmd/json?since=30s").openConnection() as HttpURLConnection
                    c.connectTimeout = 10000; c.readTimeout = 120000
                    c.inputStream.bufferedReader().use { r ->
                        backoff = 5000L
                        while (cmdRun) {
                            val l = r.readLine() ?: break
                            if (l.isBlank()) continue
                            val o = JSONObject(l)
                            if (o.optString("event") != "message") continue
                            val mid = o.optString("id")
                            if (seen.contains(mid)) continue
                            seen.add(mid); while (seen.size > 50) seen.removeAt(0)
                            if (System.currentTimeMillis() / 1000 - o.optLong("time") > 60) continue
                            val j = try { JSONObject(o.optString("message")) } catch (_: Exception) { continue }
                            val res = runCmd(j.optString("id"), j.optBoolean("on"))
                            Shared.log("Команда через інтернет: ${j.optString("id")} → $res")
                            publish()
                        }
                    }
                } catch (_: Exception) { backoff = (backoff * 2).coerceAtMost(600_000L) } // 429/збій: не довбемо ntfy, чекаємо довше (до 10 хв)
                if (cmdRun) try { Thread.sleep(backoff) } catch (_: Exception) {}
            }
        }
    }

    // ---------------- Сповіщення про споживання ----------------

    private fun checkLoad() {
        val p = Shared.loadAvg.toInt()
        val thr = intArrayOf(0, 400, 1000, 2000)
        var l = Shared.loadLevel(p)
        if (l < loadLevel && p > thr[loadLevel] * 0.9) l = loadLevel
        val now = System.currentTimeMillis()
        val nm = getSystemService(NotificationManager::class.java)
        if (l > loadLevel || (l == 3 && now - lvlAt > 300_000)) {
            lvlAt = now
            val txt = Shared.loadText(l) + " (≈ $p Вт)"
            val n = Notification.Builder(this, "load$l").setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("GridGuard").setContentText(txt).setAutoCancel(true).build()
            if (l == 3) n.flags = n.flags or Notification.FLAG_INSISTENT
            nm.notify(20 + l, n)
            if (l >= 2) { val tp = topic; thread { Net.publish("$tp-alerts", txt, "GridGuard", if (l == 3) "max" else "high") } }
        }
        if (l < loadLevel) for (k in l + 1..3) nm.cancel(20 + k)
        loadLevel = l
        Shared.curLoadLevel = l
    }

    private fun onLost() {
        Shared.log("СВІТЛО ЗНИКЛО")
        Shared.gridOk = false
        // ШВИДКЕ вимкнення: усі важкі розетки одночасно, по постійних Wi-Fi з'єднаннях, ще до будь-яких інших дій
        if (autoCut) for (d in Devices.list(this).filter { it.cut }) {
            if (!TuyaLocal.hasKey(d.id)) continue
            thread {
                val t0 = System.currentTimeMillis()
                if (TuyaLocal.setSwitch(d.id, false)) {
                    synchronized(wasOn) { if (sOn[d.id] != false) wasOn.add(d.id); cutOk.add(d.id) }
                    sOn[d.id] = false; cutByApp = true; saveCutState()
                    Shared.log("Швидко вимкнено ${d.name}: ${System.currentTimeMillis() - t0} мс")
                }
            }
        }
        Shared.outageStart = System.currentTimeMillis() / 1000
        try { Shared.outageStart = db.beginOutage(Shared.outageStart) } catch (_: Exception) {}
        val tp = topic
        thread { Net.publish("$tp-alerts", "Світло зникло. Заряд ≈ ${Shared.soc.toInt()}%", "GridGuard", "high") }
        publish()
        getSharedPreferences("cfg", MODE_PRIVATE).edit().remove("rplan").apply()
        alert("Світло зникло")
        if (!autoCut) { Shared.log("Автовимкнення вимкнено в налаштуваннях"); return }
        cutByApp = true
        for (d in Devices.list(this).filter { it.cut }) cutWithRetry(d, 0)
    }

    private fun saveCutState() {
        getSharedPreferences("cfg", MODE_PRIVATE).edit()
            .putBoolean("cutbyapp", cutByApp).putStringSet("wason", HashSet(wasOn)).putLong("cutuntil", cutUntil).putLong("precutfor", preCutFor).apply()
    }

    /** Вимикає розетку лише по Wi-Fi (хмару не чіпаємо); якщо не вдалось — повторює через 15 с, 30 с, далі щохвилини, поки триває відключення. */
    private fun cutWithRetry(d: Devices.Dev, attempt: Int) {
        thread {
            synchronized(wasOn) { if (cutOk.contains(d.id)) return@thread }
            if (!TuyaLocal.hasKey(d.id)) { if (attempt == 0) Shared.log("${d.name}: немає локального ключа — не можу вимкнути по Wi-Fi"); return@thread }
            val before: Boolean? = if (attempt == 0) sOn[d.id] else null
            if (before == false) {
                if (synchronized(cdOn) { cdOn.contains(d.id) }) { synchronized(wasOn) { wasOn.add(d.id) }; saveCutState(); Shared.log("${d.name}: вимкнулась сама за таймером розетки") }
                synchronized(wasOn) { cutOk.add(d.id) }
                Shared.log("${d.name}: вже вимкнена")
                return@thread
            }
            if (attempt == 0) synchronized(wasOn) { wasOn.add(d.id) }
            saveCutState()
            val ok = try { TuyaLocal.setSwitch(d.id, false) } catch (e: Exception) { false }
            if (ok) { sOn[d.id] = false; synchronized(wasOn) { cutOk.add(d.id) }; Shared.log("Вимкнено ${d.name}: ок" + (if (attempt > 0) " (спроба ${attempt + 1})" else "")); return@thread }
            if (attempt == 0 || attempt % 5 == 0) Shared.log("Вимкнено ${d.name}: не відповідає по Wi-Fi, спроба ${attempt + 1} — повторю")
            if (attempt == 3) { val tp = topic; thread { Net.publish("$tp-alerts", "Не можу вимкнути ${d.name}: розетка не відповідає по Wi-Fi. Пробую далі.", "GridGuard", "high") } }
            val delay = when (attempt) { 0 -> 15_000L; 1 -> 30_000L; else -> 60_000L }
            h.postDelayed({ if (cutByApp && (Shared.gridOk == false || System.currentTimeMillis() < cutUntil)) cutWithRetry(d, attempt + 1) }, delay)
        }
    }

    /** Графік ДТЕК: за 5 хв до відключення вимикаємо наперед; якщо світло так і не зникло — вмикаємо після кінця вікна. */
    private var socLogAt = 0L
    private fun scheduleCheck(now: Long) {
        if (now - socLogAt > 5 * 60_000L && Shared.live != null) { socLogAt = now; Shared.log("АКБ ${Shared.soc.toInt()}%, ${"%.1f".format(Shared.live!!.batt)} В, навантаження ${Shared.live!!.pLoad} Вт, мережа ${if (Shared.gridOk == false) "нема" else "є"}") }
        runPlan(now)
        enforce(now)
        armOffline(now)
        if (now - lastUpd > 3 * 3600_000L) { lastUpd = now; thread { Updater.check(applicationContext, false) } }
        if (now - lastSched < 10_000) return
        lastSched = now
        Schedule.refresh()

        // Вікно відключення за графіком минуло, а світло є — вмикаємо розетки
        if (cutByApp && grid == Grid.OK && cutUntil > 0 && now >= minOf(cutUntil + restoreWaitMin * 60_000L, preCutFor + 20 * 60_000L)) {
            Shared.log("Світло не зникло за графіком — вмикаю розетки назад")
            restoreAll(0)
        }
        // Світло вже є, а розетки досі вимкнені нами (наприклад, застосунок перезапускали) — вмикаємо по черзі
        if (cutByApp && grid == Grid.OK && cutUntil == 0L) {
            Shared.log("Світло є, розетки ще вимкнені — вмикаю по черзі")
            restoreAll(restoreWaitMin)
        }

        if (!autoCut || !planB()) return
        val o = Schedule.next(now) ?: return
        if (now >= o[0] - 5 * 60_000L && now < o[1] && preCutFor != o[0]) {
            preCutFor = o[0]
            cutUntil = o[1]
            cutByApp = true
            getSharedPreferences("cfg", MODE_PRIVATE).edit().remove("rplan").apply()
            saveCutState()
            Shared.log("За графіком відключення о ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(o[0]))} — вимикаю розетки наперед")
            alert("Відключення за графіком скоро — вимикаю важких споживачів")
            for (d in Devices.list(this).filter { it.cut }) cutWithRetry(d, 0)
        }
    }

    /** Страховка без Wi-Fi: таймер у розетці. Увімкнена — сама вимкнеться за 5 хв до відключення; вимкнена нами — сама ввімкнеться після відключення (якщо застосунок живий, він щоразу відсуває таймер). */
    private fun planB(): Boolean = getSharedPreferences("cfg", MODE_PRIVATE).getString("plan", "B") == "B"

    private fun armOffline(now: Long) {
        if (!autoCut || now - lastArm < 5 * 60_000L) return
        lastArm = now
        val o = Schedule.next(now) ?: return
        val devs = Devices.list(this).filter { it.cut }
        val keep = Devices.list(this).filter { !it.cut }
        thread {
            // Захищені розетки (холодильник, кухня, кондиціонер): знімаємо залишковий таймер, щоб вони самі не вимкнулись
            for (d in keep) {
                if (cdCleared.contains(d.id) || !TuyaLocal.hasKey(d.id)) continue
                if (TuyaLocal.setCountdown(d.id, 0)) { cdCleared.add(d.id); Shared.log("${d.name}: залишковий таймер у розетці скасовано") }
            }
            for (d in devs) {
                if (!TuyaLocal.hasKey(d.id)) continue
                val on = sOn[d.id]
                var sec = 0L
                if (on == true && planB() && grid == Grid.OK && o[0] - 5 * 60_000L > now) {
                    sec = (o[0] - 5 * 60_000L - now) / 1000
                } else if (on == false && cutByApp && d.restoreMin != null && synchronized(wasOn) { wasOn.contains(d.id) }) {
                    var at = (if (cutUntil > 0) cutUntil else o[1]) + (restoreWaitMin + d.restoreMin) * 60_000L
                    at = maxOf(at, now + (if (grid == Grid.LOST) 25 else 10) * 60_000L)
                    sec = (at - now) / 1000
                }
                val armed = synchronized(cdOn) { cdOn.contains(d.id) }
                if (sec in 60..86400) {
                    val ok = TuyaLocal.setCountdown(d.id, sec.toInt())
                    if (ok) { synchronized(cdOn) { cdOn.add(d.id) }; Shared.timers[d.id] = Pair(now + sec * 1000, on == true) }
                    Shared.log("Таймер у розетці ${d.name}: ${sec / 60} хв → " + (if (ok) "ок, у розетці ${TuyaLocal.dps(d.id)?.get("9")}" else "не вдалось"))
                } else if (armed) {
                    val ok = TuyaLocal.setCountdown(d.id, 0)
                    if (ok) { synchronized(cdOn) { cdOn.remove(d.id) }; Shared.timers.remove(d.id) }
                    Shared.log("Таймер у розетці ${d.name} скасовано: " + (if (ok) "ок" else "не вдалось"))
                }
            }
        }
    }

    /** Світла нема, а важка розетка ввімкнена (хтось увімкнув, не вдалось раніше тощо) — вимикаємо знову. */
    private fun enforce(now: Long) {
        if (grid != Grid.LOST || !autoCut || now - lastEnf < 20_000) return
        lastEnf = now
        for (d in Devices.list(this).filter { it.cut }) {
            if (d.id in manualOk && manualHold[d.id] == Shared.outageStart) continue   // вмикнув вручну — не чіпаємо
            if (sOn[d.id] == true && now - (enfAt[d.id] ?: 0L) > 120_000L) {
                enfAt[d.id] = now
                Shared.log("Світла нема, а ${d.name} увімкнена — вимикаю")
                synchronized(wasOn) { cutOk.remove(d.id) }
                cutByApp = true
                cutWithRetry(d, 0)
            }
        }
    }

    private fun restoreAll(baseMin: Int) {
        if (!cutByApp) return
        val on: Set<String> = synchronized(wasOn) { HashSet(wasOn) }
        Devices.planRestore(this, baseMin, on)
        cutByApp = false
        cutUntil = 0
        synchronized(wasOn) { cutOk.clear(); wasOn.clear() }
        saveCutState()
        Shared.log("План увімкнення розеток складено (по одній кожні 5 хв)")
    }

    /** Виконує те, що вже настав час увімкнути. Працює і після перезапуску застосунку. */
    private var lastSocHold = 0L
    private var capAt = 0L

    /** Точна корисна ємність батареї за реальними розрядами (Вт·год на 100% заряду). */
    private fun calibrateCap(now: Long) {
        if (now - capAt < 6 * 3600_000L) return
        capAt = now
        try {
            val db = Db.get(this); val vals = ArrayList<Double>()
            for (e in db.events(now / 1000 - 30 * 86400L).filter { it[1] > 0 }.takeLast(12)) {
                if (e[1] - e[0] < 20 * 60) continue
                val r = db.range(e[0], e[1]); val d = r.socA - r.socB
                if (r.socA > 0 && d >= 15 && r.wh > 100) vals.add(r.wh / (d / 100.0))
            }
            if (vals.size < 3) return
            vals.sort(); val med = vals[vals.size / 2]
            if (med !in 2000.0..12000.0) return
            val cur = Shared.capOf(getSharedPreferences("cfg", MODE_PRIVATE).getString("cap", "5300"))
            if (Math.abs(med - cur) / cur > 0.03) {
                getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("cap", (Math.round(med / 10) * 10).toString()).apply()
                capWh = Math.round(med / 10) * 10.0
                Shared.log("Ємність уточнено за ${vals.size} розрядами: ${capWh.toInt()} Вт·год (було ${cur.toInt()})")
            }
        } catch (_: Throwable) {}
    }

    private fun runPlan(now: Long) {
        calibrateCap(now)
        Dehu.tick(now)
        val p = getSharedPreferences("cfg", MODE_PRIVATE)
        val set = HashSet(p.getStringSet("rplan", emptySet()) ?: emptySet())
        if (set.isEmpty()) return
        var changed = false
        for (e in ArrayList(set)) {
            val parts = e.split("|")
            if (parts.size < 3) { set.remove(e); changed = true; continue }
            val due = parts[1].toLongOrNull() ?: 0L
            if (due > now) continue
            if (grid == Grid.LOST) continue   // світла знову нема — не вмикаємо
            set.remove(e); changed = true
            val id = parts[0]; val n = parts[2].toIntOrNull() ?: 0
            val name = Devices.list(this).firstOrNull { it.id == id }?.name ?: id
            thread {
                val err = try { if (TuyaLocal.setSwitch(id, true)) { sOn[id] = true; null } else "не відповідає по Wi-Fi" } catch (x: Exception) { "виняток " + x.message }
                Shared.log("Увімкнено $name: " + (err ?: "ок"))
                if (err != null && n < 6) {
                    val q = getSharedPreferences("cfg", MODE_PRIVATE)
                    val s2 = HashSet(q.getStringSet("rplan", emptySet()) ?: emptySet())
                    s2.add(id + "|" + (System.currentTimeMillis() + 120_000L) + "|" + (n + 1))
                    q.edit().putStringSet("rplan", s2).apply()
                }
            }
        }
        if (changed) p.edit().putStringSet("rplan", set).apply()
    }

    private fun onRestored() {
        Shared.log("Світло повернулось")
        Shared.okSince = System.currentTimeMillis() / 1000
        Shared.gridOk = true
        try { db.outageEnd(System.currentTimeMillis() / 1000) } catch (_: Exception) {}
        Shared.outageStart = 0
        val tp = topic
        thread { Net.publish("$tp-alerts", "Світло повернулось. Заряд ≈ ${Shared.soc.toInt()}%", "GridGuard", "default") }
        publish()
        alert("Світло повернулось. Увімкну розетки через $restoreWaitMin хв")
        restoreAll(restoreWaitMin)
    }
}
