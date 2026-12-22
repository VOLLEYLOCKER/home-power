package ua.home.gridguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = context.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (p.getBoolean("run", false) && Shared.stationAllowed()) {
            try {
                context.startForegroundService(Intent(context, BridgeService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
