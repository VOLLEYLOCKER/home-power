package ua.home.gridguard

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Shared {
    @Volatile var status: String = "Не запущено"
    private val lines = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun log(s: String) {
        lines.add(fmt.format(Date()) + "  " + s)
        while (lines.size > 40) lines.removeAt(0)
    }

    @Synchronized
    fun logText(): String = lines.asReversed().joinToString("\n")
}
