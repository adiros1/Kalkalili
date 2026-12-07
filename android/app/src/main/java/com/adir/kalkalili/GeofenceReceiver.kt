package com.adir.kalkalili

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val ev = GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) return
        if (ev.geofenceTransition != Geofence.GEOFENCE_TRANSITION_DWELL && ev.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER) return
        ev.triggeringGeofences?.firstOrNull()?.let { g -> Geo.place(c, g.requestId)?.let { Geo.notifyPlace(c, it) } }
    }
}
