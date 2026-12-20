package ua.home.gridguard

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/** Маленький сервер станції в домашній мережі: інші телефони вдома беруть дані й керують розетками напряму (без інтернету і хмари). */
class HubServer(private val topic: String, private val state: () -> JSONObject, private val cmd: (String, Boolean) -> String, private val extra: (String, Map<String, String>) -> JSONObject?) {
    @Volatile private var ss: ServerSocket? = null

    fun start() {
        thread {
            try {
                val s = ServerSocket(8787)
                ss = s
                while (true) { val c = s.accept(); thread { handle(c) } }
            } catch (e: Exception) { if (ss?.isClosed != true) Shared.log("Сервер станції: " + e.message) }
        }
    }

    fun stop() { try { ss?.close() } catch (_: Exception) {} }

    private fun handle(c: Socket) {
        try {
            c.use {
                it.soTimeout = 4000
                val line = BufferedReader(InputStreamReader(it.getInputStream())).readLine() ?: return
                val path = line.split(" ").getOrNull(1) ?: return
                val q = path.substringAfter('?', "")
                val ps = HashMap<String, String>()
                for (kv in q.split("&")) { val i = kv.indexOf('='); if (i > 0) ps[kv.substring(0, i)] = URLDecoder.decode(kv.substring(i + 1), "UTF-8") }
                var code = 200
                val out: JSONObject
                if (ps["k"] != topic) { code = 403; out = JSONObject().put("err", "bad key") }
                else {
                    val route = path.substringBefore('?')
                    if (route == "/live" || route == "/hist" || route == "/log") out = extra(route, ps) ?: JSONObject().put("err", "bad request")
                    else {
                        var r: String? = null
                        if (route == "/c") r = cmd(ps["id"] ?: "", ps["on"] == "1")
                        out = state()
                        if (r != null) out.put("r", r)
                    }
                }
                val b = out.toString().toByteArray(Charsets.UTF_8)
                val os = it.getOutputStream()
                os.write(("HTTP/1.1 $code OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray())
                os.write(b); os.flush()
            }
        } catch (_: Exception) {}
    }
}
