package ua.home.gridguard

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Безкоштовна «пошта» ntfy.sh: телефон сервера кладе туди дані, телефон дружини їх забирає. */
object Net {
    /** Причина відмови з відповіді ntfy (напр. «too many requests» / ліміт повідомлень за добу). */
    private fun errBody(c: HttpURLConnection): String = try { (c.errorStream?.bufferedReader()?.readText() ?: "").take(160) } catch (_: Exception) { "" }

    fun publish(topic: String, body: String, title: String? = null, priority: String? = null): String? {
        return try {
            val c = URL("https://ntfy.sh/$topic").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 8000; c.readTimeout = 8000
            if (title != null) c.setRequestProperty("Title", title)
            if (priority != null) c.setRequestProperty("Priority", priority)
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code in 200..299) null else "ntfy код $code " + errBody(c)
        } catch (e: Exception) { "ntfy: " + e.message }
    }

    /** Двійкове вкладення (gzip). */
    fun publishBytes(topic: String, body: ByteArray, title: String, filename: String): String? {
        return try {
            val c = URL("https://ntfy.sh/$topic").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.connectTimeout = 10000; c.readTimeout = 60000
            c.setRequestProperty("Title", title); c.setRequestProperty("Filename", filename)
            c.doOutput = true; c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (code in 200..299) null else "ntfy код $code " + errBody(c)
        } catch (e: Exception) { "ntfy: " + e.message }
    }

    /** Усі повідомлення теми за 12 годин (від старих до нових). */
    fun fetch(topic: String): List<JSONObject> {
        val c = URL("https://ntfy.sh/$topic/json?poll=1&since=12h").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        if (c.responseCode !in 200..299) throw IllegalStateException("ntfy код ${c.responseCode}")
        val out = ArrayList<JSONObject>()
        c.inputStream.bufferedReader().useLines { seq ->
            for (l in seq) {
                if (l.isBlank()) continue
                val o = JSONObject(l)
                if (o.optString("event") != "message") continue
                try { out.add(JSONObject(o.optString("message"))) } catch (_: Exception) {}
            }
        }
        return out
    }
}
