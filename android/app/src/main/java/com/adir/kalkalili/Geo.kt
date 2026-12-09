package com.adir.kalkalili

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import org.json.JSONArray
import org.json.JSONObject

// התראות לפי מיקום: האפליקציה (הווב) שולחת רשימת מקומות + מצב כלכלי, וכאן נרשמים "גדרות" סביב המקומות
object Geo {
    private const val PREFS = "geo"
    private const val CHANNEL = "smart_shopping"
    const val COOLDOWN_MS = 8 * 60 * 60 * 1000L  // לא יותר מהתראה אחת למקום ב-8 שעות

    fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasFine(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun hasBackground(c: Context) = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun hasNotify(c: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun pending(c: Context): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(c, 0, Intent(c, GeofenceReceiver::class.java), flags)
    }

    @SuppressLint("MissingPermission")
    fun register(c: Context) {
        val client = LocationServices.getGeofencingClient(c)
        client.removeGeofences(pending(c))
        val p = prefs(c)
        if (!p.getBoolean("enabled", false) || !hasFine(c) || !hasBackground(c)) return
        val places = try { JSONArray(p.getString("places", "[]")) } catch (e: Exception) { JSONArray() }
        val fences = ArrayList<Geofence>()
        for (i in 0 until minOf(places.length(), 95)) {
            val o = places.getJSONObject(i)
            fences.add(Geofence.Builder()
                .setRequestId(o.getString("id"))
                .setCircularRegion(o.getDouble("lat"), o.getDouble("lng"), o.optDouble("r", 200.0).toFloat())
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                // DWELL = נשארת באזור כ-2 דקות (לא סתם נסעת לידו)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_DWELL)
                .setLoiteringDelay(120_000)
                .build())
        }
        if (fences.isEmpty()) return
        val req = GeofencingRequest.Builder().setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_DWELL).addGeofences(fences).build()
        client.addGeofences(req, pending(c))
    }

    fun place(c: Context, id: String): JSONObject? {
        val places = try { JSONArray(prefs(c).getString("places", "[]")) } catch (e: Exception) { return null }
        for (i in 0 until places.length()) if (places.getJSONObject(i).optString("id") == id) return places.getJSONObject(i)
        return null
    }

    // בונה את ההודעה לפי המצב הכלכלי האחרון שהאפליקציה שמרה
    fun notifyPlace(c: Context, o: JSONObject, force: Boolean = false) {
        val p = prefs(c)
        val id = o.optString("id")
        val now = System.currentTimeMillis()
        if (!force && now - p.getLong("last_$id", 0) < COOLDOWN_MS) return
        val st = try { JSONObject(p.getString("status", "{}")) } catch (e: Exception) { JSONObject() }
        val name = o.optString("name")
        var body = st.optString("body", "פתח את כלכלילי לראות כמה נשאר לך בתקציב")
        val sale = o.optString("sale")
        if (sale.isNotEmpty()) body += "\n" + (if (st.optBoolean("saleOk", false)) st.optString("saleYes") else st.optString("saleNo")).replace("{sale}", sale)
        val title = st.optString("title", "📍 $name").replace("{place}", name)
        show(c, id.hashCode(), title, body)
        p.edit().putLong("last_$id", now).apply()
    }

    fun show(c: Context, nid: Int, title: String, body: String, open: String = "") {
        if (!hasNotify(c)) return
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "קניות חכמות לפי מיקום", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(c, nid, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("open", open),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF5B6CFF.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(nid, n)
    }
}
