package ua.home.gridguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = context.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        // сервер стартує завжди, якщо це не режим перегляду (раніше залежало від прапорця run, який міг скинутись)
        if (Shared.stationAllowed() && p.getString("mode", "hub") != "view") {
            p.edit().putBoolean("run", true).apply()
            // після оновлення відкриваємо застосунок знову (дозволено, якщо видано «Поверх інших вікон»)
            if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && android.provider.Settings.canDrawOverlays(context)) {
                try { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
            try {
                context.startForegroundService(Intent(context, BridgeService::class.java))
            } catch (_: Exception) {
                // система не дала стартувати у фоні: просимо відкрити застосунок одним дотиком
                try {
                    val nm = context.getSystemService(android.app.NotificationManager::class.java)
                    nm.createNotificationChannel(android.app.NotificationChannel("alert", "Світло", android.app.NotificationManager.IMPORTANCE_HIGH))
                    val pi = android.app.PendingIntent.getActivity(context, 7, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), android.app.PendingIntent.FLAG_IMMUTABLE)
                    nm.notify(31, android.app.Notification.Builder(context, "alert").setSmallIcon(android.R.drawable.stat_sys_warning)
                        .setContentTitle("GridGuard зупинений").setContentText("Натисніть, щоб запустити сервер").setContentIntent(pi).setAutoCancel(true).build())
                } catch (_: Exception) {}
            }
        }
    }
}
