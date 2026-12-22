package ua.home.gridguard

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Мінімальний клієнт Tuya Cloud (регіон EU): токен + команда вмикання/вимикання розетки. */
class Tuya(private val clientId: String, private val secret: String) {
    private val base = "https://openapi.tuyaeu.com"
    private var token: String? = null
    private var tokenUntil = 0L

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun sha256(s: String) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

    private fun hmac(s: String): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return hex(m.doFinal(s.toByteArray())).uppercase()
    }

    private fun call(method: String, path: String, body: String?, withToken: Boolean): JSONObject {
        val t = System.currentTimeMillis().toString()
        val nonce = UUID.randomUUID().toString()
        val stringToSign = method + "\n" + sha256(body ?: "") + "\n\n" + path
        val str = clientId + (if (withToken) token ?: "" else "") + t + nonce + stringToSign
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.setRequestProperty("client_id", clientId)
        c.setRequestProperty("sign", hmac(str))
        c.setRequestProperty("t", t)
        c.setRequestProperty("sign_method", "HMAC-SHA256")
        c.setRequestProperty("nonce", nonce)
        if (withToken) c.setRequestProperty("access_token", token ?: "")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
        return JSONObject(text)
    }

    @Synchronized
    private fun ensureToken() {
        if (token != null && System.currentTimeMillis() < tokenUntil) return
        token = null
        val r = call("GET", "/v1.0/token?grant_type=1", null, false)
        if (!r.optBoolean("success")) throw IllegalStateException("токен: " + r.optString("msg", r.toString()))
        val res = r.getJSONObject("result")
        token = res.getString("access_token")
        tokenUntil = System.currentTimeMillis() + (res.optLong("expire_time", 7200) - 300) * 1000
    }

    /** null, якщо розетка прийняла команду; інакше текст помилки. Спершу по Wi-Fi, потім через хмару. */
    fun setSwitch(device: String, on: Boolean): String? {
        if (TuyaLocal.setSwitch(device, on)) return null
        return setSwitchCloud(device, on)
    }

    private val cloudBlock = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val cloudLastTry = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun setSwitchCloud(device: String, on: Boolean): String? {
        // Ліміти Tuya: не частіше разу на 2 хв на розетку; якщо хмара каже «offline» (2001) — мовчимо 10 хв.
        val nw = System.currentTimeMillis()
        if (nw < (cloudBlock[device] ?: 0L)) return "хмара: розетка offline, чекаю"
        if (nw - (cloudLastTry[device] ?: 0L) < 120_000L) return "хмара: щойно пробували"
        cloudLastTry[device] = nw
        var last = "невідомо"
        for (attempt in 0..1) {
            ensureToken()
            var retry = false
            for (code in listOf("switch_1", "switch")) {
                val body = """{"commands":[{"code":"$code","value":$on}]}"""
                val r = call("POST", "/v1.0/devices/$device/commands", body, true)
                if (r.optBoolean("success")) return null
                last = code + ": " + r.optInt("code", 0) + " " + r.optString("msg", r.toString())
                val err = r.optInt("code", 0)
                if (err == 2001) { cloudBlock[device] = System.currentTimeMillis() + 600_000L; return last }
                if (err == 1010 || err == 1011) { token = null; retry = true; break }
            }
            if (!retry) return last
        }
        return last
    }

    /** true/false — стан розетки; null — не вдалося дізнатись. */
    fun getSwitch(device: String): Boolean? {
        if (TuyaLocal.hasKey(device)) return TuyaLocal.status(device) // з локальним ключем хмару не смикаємо
        try {
            ensureToken()
            val r = call("GET", "/v1.0/devices/$device/status", null, true)
            if (!r.optBoolean("success")) {
                val err = r.optInt("code", 0)
                if (err == 1010 || err == 1011) token = null
                return null
            }
            val a = r.getJSONArray("result")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val c = o.optString("code")
                if (c == "switch_1" || c == "switch") return o.optBoolean("value")
            }
        } catch (_: Exception) {}
        return null
    }

    /** Стан розетки з хмари (навіть якщо є локальний ключ). Один запит. */
    fun cloudStatus(device: String): Boolean? {
        try {
            ensureToken()
            val r = call("GET", "/v1.0/devices/$device/status", null, true)
            if (!r.optBoolean("success")) { val e = r.optInt("code", 0); if (e == 1010 || e == 1011) token = null; return null }
            val a = r.getJSONArray("result")
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); val c = o.optString("code"); if (c == "switch_1" || c == "switch") return o.optBoolean("value") }
        } catch (_: Exception) {}
        return null
    }

    @Volatile var cloudCalls = 0
    /** Стан кількох розеток одним запитом (якщо хмара не підтримує пакетний — по одній). id → увімкнено. */
    fun cloudStatusMany(ids: List<String>): Map<String, Boolean> {
        val out = HashMap<String, Boolean>()
        if (ids.isEmpty()) return out
        try {
            ensureToken()
            for (p in listOf("/v1.0/devices/status?device_ids=", "/v1.0/iot-03/devices/status?device_ids=")) {
                cloudCalls++
                val r = call("GET", p + ids.joinToString(","), null, true)
                if (!r.optBoolean("success")) { val e = r.optInt("code", 0); if (e == 1010 || e == 1011) token = null; continue }
                val a = r.optJSONArray("result") ?: continue
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i); val id = o.optString("id"); val st = o.optJSONArray("status") ?: continue
                    for (k in 0 until st.length()) { val s = st.getJSONObject(k); val c = s.optString("code"); if (c == "switch_1" || c == "switch") out[id] = s.optBoolean("value") }
                }
                if (out.isNotEmpty()) return out
            }
        } catch (_: Exception) {}
        for (id in ids) { cloudCalls++; cloudStatus(id)?.let { out[id] = it } }
        return out
    }

    /** Усі пристрої проєкту: id, назва, онлайн. Кидає виняток з текстом помилки. */
    fun listDevices(): List<Triple<String, String, Boolean>> {
        ensureToken()
        val r = call("GET", "/v1.0/iot-01/associated-users/devices?size=100", null, true)
        if (!r.optBoolean("success")) throw IllegalStateException("${r.optInt("code", 0)} ${r.optString("msg", r.toString())}")
        val a = r.getJSONObject("result").optJSONArray("devices") ?: return emptyList()
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            TuyaLocal.saveKey(o.optString("id"), o.optString("local_key"))
            Triple(o.optString("id"), o.optString("name"), o.optBoolean("online"))
        }
    }

    /** Текст-діагноз для кнопки «Перевірити Tuya». */
    fun check(): String {
        return try {
            token = null
            ensureToken()
            val l = listDevices()
            "Ключі Tuya працюють. Пристроїв: ${l.size}\n" + l.joinToString("\n") { (if (it.third) "● " else "○ ") + it.second }
        } catch (e: Exception) { "ПОМИЛКА Tuya: " + e.message }
    }
}
