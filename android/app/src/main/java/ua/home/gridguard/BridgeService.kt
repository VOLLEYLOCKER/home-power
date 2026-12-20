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
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.concurrent.thread

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BridgeService : Service() {

    private class Dev(val id: String, val name: String, val restoreMin: Int?)

    // Усі розетки, які вимикаємо при зникненні світла (як у роботі), і хто вмикається назад та коли (хв після паузи).
    private val devices = listOf(
        Dev("bf9f8c99ac8efc251eii9s", "великий бойлер", 0),
        Dev("bf17f801d08495a5644cds", "маленький бойлер", 5),
        Dev("bf8298e71c215b7391sbr3", "обігрівач", 10),
        Dev("bf88f44fd2f19e1539nbjh", "кондер", null),
        Dev("bf704dab6411e7005ehksz", "T34 кухонна техніка", null)
    )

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
    private val restoreJobs = ArrayList<Runnable>()
    private var lastNotif = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("main", "GridGuard", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("alert", "Світло", NotificationManager.IMPORTANCE_HIGH))
        val n = notif("Запуск…", "main")
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gridguard:ble").also { it.acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        mac = p.getString("mac", mac)!!.trim().uppercase()
        autoCut = p.getBoolean("autocut", true)
        val id = p.getString("tid", "")!!.trim()
        val sec = p.getString("tsec", "")!!.trim()
        tuya = if (id.isNotEmpty() && sec.isNotEmpty()) Tuya(id, sec) else null
        Shared.log("Старт. Tuya: " + (if (tuya != null) "є ключі" else "НЕМАЄ ключів") + ", автовимкнення: " + autoCut)
        h.removeCallbacksAndMessages(null)
        connect()
        h.postDelayed(tick, 1000)
        return START_STICKY
    }

    override fun onDestroy() {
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
            getSystemService(NotificationManager::class.java).notify(1, notif(s, "main"))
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
            try { poll() } catch (e: Exception) { Shared.log("poll: " + e.message) }
            h.postDelayed(this, 1000)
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
        val req = Modbus.readRequest(4, 25201, 7)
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
        val regs = try { Modbus.parse(buf, 4, 7) } catch (e: Exception) {
            rx.reset(); waiting = false; fails++; return
        } ?: return
        rx.reset()
        waiting = false
        fails = 0
        onSample(regs[0], regs[4] / 10.0, regs[5] / 10.0, regs[6] / 10.0)
    }

    // ---------------- Логіка мережі ----------------

    private fun onSample(workState: Int, batt: Double, inv: Double, gridV: Double) {
        val names = mapOf(0 to "PowerOn", 1 to "SelfTest", 2 to "OffGrid", 3 to "Grid-Tie", 4 to "Bypass", 5 to "Stop", 6 to "Grid Charging")
        val gname = when (grid) { Grid.OK -> "світло є"; Grid.LOST -> "СВІТЛА НЕМАЄ"; else -> "визначаю" }
        setStatus("Мережа ${"%.1f".format(gridV)} V — $gname\nРежим: ${names[workState] ?: workState}\nАкумулятор ${"%.1f".format(batt)} V, інвертор ${"%.1f".format(inv)} V")

        // Захист від сміття: якщо акумулятор «0 В», дані не вважаємо справжніми.
        if (batt < 20.0) return

        if (gridV < 150.0) { lowCnt++; highCnt = 0 }
        else if (gridV >= 180.0) { highCnt++; lowCnt = 0 }
        else { lowCnt = 0; highCnt = 0 }

        if (grid == Grid.UNKNOWN && highCnt >= 3) { grid = Grid.OK; Shared.log("Світло є (${"%.0f".format(gridV)} V)") }
        if (grid != Grid.LOST && lowCnt >= 2) { grid = Grid.LOST; onLost() }
        else if (grid == Grid.LOST && highCnt >= 10) { grid = Grid.OK; onRestored() }
    }

    private fun onLost() {
        Shared.log("СВІТЛО ЗНИКЛО")
        for (r in restoreJobs) h.removeCallbacks(r)
        restoreJobs.clear()
        alert("Світло зникло")
        val t = tuya
        if (!autoCut) { Shared.log("Автовимкнення вимкнено в налаштуваннях"); return }
        if (t == null) { Shared.log("Немає ключів Tuya — розетки не вимикаю"); return }
        cutByApp = true
        for (d in devices) {
            thread {
                val ok = try { t.setSwitch(d.id, false) } catch (e: Exception) { Shared.log("Tuya ${d.name}: ${e.message}"); false }
                Shared.log("Вимкнено ${d.name}: " + if (ok) "ок" else "ПОМИЛКА")
            }
        }
    }

    private fun onRestored() {
        Shared.log("Світло повернулось")
        alert("Світло повернулось. Увімкну розетки через $restoreWaitMin хв")
        val t = tuya ?: return
        if (!cutByApp) return
        for (d in devices) {
            val m = d.restoreMin ?: continue
            val r = Runnable {
                thread {
                    val ok = try { t.setSwitch(d.id, true) } catch (e: Exception) { Shared.log("Tuya ${d.name}: ${e.message}"); false }
                    Shared.log("Увімкнено ${d.name}: " + if (ok) "ок" else "ПОМИЛКА")
                }
            }
            restoreJobs.add(r)
            h.postDelayed(r, (restoreWaitMin + m) * 60_000L)
        }
        cutByApp = false
    }
}
