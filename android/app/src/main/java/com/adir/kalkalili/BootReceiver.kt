package com.adir.kalkalili

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// אחרי הפעלה מחדש של הטלפון / עדכון האפליקציה - רושמים שוב את המקומות
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) { Geo.register(c); SyncWorker.schedule(c); BudgetWidget.update(c) }
}
