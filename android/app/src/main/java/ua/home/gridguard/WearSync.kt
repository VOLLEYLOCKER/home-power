package ua.home.gridguard

import android.content.Context
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable

/** Передає на годинник код сервера й адреси (годинник сам ввести їх не може). Тихо нічого не робить, якщо годинника немає. */
object WearSync {
    private var sent = ""
    fun push(ctx: Context, topic: String, hubIp: String, tsIp: String) {
        if (topic.isBlank()) return
        val key = "$topic|$hubIp|$tsIp"
        if (key == sent) return
        try {
            val req = PutDataMapRequest.create("/cfg")
            req.dataMap.putString("topic", topic); req.dataMap.putString("hubip", hubIp); req.dataMap.putString("tsip", tsIp)
            req.dataMap.putLong("ts", System.currentTimeMillis())
            Wearable.getDataClient(ctx.applicationContext).putDataItem(req.asPutDataRequest().setUrgent()).addOnSuccessListener { sent = key }
        } catch (_: Throwable) {}
    }
}
