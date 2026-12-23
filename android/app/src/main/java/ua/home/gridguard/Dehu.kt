package ua.home.gridguard

import org.json.JSONObject

/** Осушувач (окремий Wi-Fi пристрій Tuya): меню керування. Коди: 1 живлення, 2 задана вологість, 4 вентилятор, 5 режим, 6 вологість, 7 температура. */
object Dehu {
    const val ID = "bf4ffa26cf268e7fabyum7"
    /** Ручне ввімкнення під час відключення: id → початок відключення. */
    val manualHold = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile var offAt = 0L   // таймер вимкнення (мс)

    fun mark(on: Boolean) { if (on) manualHold[ID] = Shared.outageStart else manualHold.remove(ID) }

    private fun parse(): Map<String, String> {
        val s = TuyaLocal.lastDps[ID] ?: return emptyMap()
        val m = HashMap<String, String>()
        for (p in s.trim('{', '}').split(", ")) { val i = p.indexOf('='); if (i > 0) m[p.substring(0, i)] = p.substring(i + 1) }
        return m
    }

    fun state(): JSONObject {
        val m = parse(); val o = JSONObject()
        if (m.isEmpty()) return o.put("ok", false)
        o.put("ok", true).put("on", m["1"] == "true")
        m["2"]?.toIntOrNull()?.let { o.put("set", it) }
        m["4"]?.let { o.put("fan", it) }
        m["5"]?.let { o.put("mode", it) }
        m["6"]?.toIntOrNull()?.let { o.put("hum", it) }
        m["7"]?.toIntOrNull()?.let { o.put("temp", it) }
        o.put("off", offAt)
        return o
    }

    /** Команда меню: dp і готове JSON-значення (число, true/false, "рядок"). Повертає "ok" або помилку. */
    fun cmd(dp: String, raw: String): String {
        if (dp == "timer") { val mins = raw.toIntOrNull() ?: 0; offAt = if (mins > 0) System.currentTimeMillis() + mins * 60_000L else 0L
            Shared.log("Осушувач: таймер вимкнення " + (if (mins > 0) "$mins хв" else "скасовано")); return "ok" }
        if (dp == "1") { val on = raw == "true"; val ok = TuyaLocal.setSwitch(ID, on); if (ok) { mark(on); if (!on) offAt = 0L; TuyaLocal.dps(ID) }
            Shared.log("Осушувач: " + (if (on) "увімкнено" else "вимкнено") + " з меню: " + (if (ok) "ок" else "не відповідає")); return if (ok) "ok" else "осушувач не відповідає по Wi-Fi" }
        val ok = TuyaLocal.setRaw(ID, dp, raw)
        val m = TuyaLocal.dps(ID)
        val back = m?.get(dp)
        Shared.log("Осушувач: параметр $dp = $raw → " + (if (ok) "ок" else "не прийнято") + ", зараз $back")
        return if (!ok) "осушувач не відповідає по Wi-Fi" else if (back != null && back != raw.trim('"')) "осушувач залишив значення $back" else "ok"
    }

    /** Викликати з основного циклу: вимикає за таймером. */
    fun tick(now: Long) {
        if (offAt in 1..now) { offAt = 0L; Thread { val ok = TuyaLocal.setSwitch(ID, false); if (ok) mark(false); Shared.log("Осушувач: вимкнено за таймером: " + (if (ok) "ок" else "не вдалось")) }.start() }
    }
}
