package ua.home.gridguard.wear

import android.content.Context
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.WearableListenerService

/** Приймає з телефона код сервера й адреси (один раз, сам). */
class CfgService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED || e.dataItem.uri.path != "/cfg") continue
            val m = DataMapItem.fromDataItem(e.dataItem).dataMap
            getSharedPreferences("cfg", Context.MODE_PRIVATE).edit()
                .putString("topic", m.getString("topic", "")).putString("hubip", m.getString("hubip", "")).putString("tsip", m.getString("tsip", "")).apply()
        }
    }
}
