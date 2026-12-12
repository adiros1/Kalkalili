package com.adir.kalkalili

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads ONLY Google Wallet payment notifications ("₪10.00 · BABA SHOP") so a tap-to-pay purchase shows in the app
 * the same second, before the card sync brings it. Every other app's notifications are ignored on the spot and never stored.
 * The purchase is queued on the phone; the web app picks it up, adds it as a "not yet synced" card purchase,
 * and drops it by itself when the real transaction arrives from the card company.
 */
class WalletListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg !in PKGS && pkg != GMS) return
        try {
            val ex = sbn.notification.extras
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
            val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim() ?: ""
            val all = "$title\n$text"
            if (SKIP.containsMatchIn(all)) return                       // declined / refund / setup messages
            // On many phones the tap-to-pay notification is posted by Google Play services, not by the Wallet app.
            // From there we accept ONLY a payment line: an amount plus a masked card ("••0764"); everything else is ignored.
            if (pkg == GMS && !CARD.containsMatchIn(all)) return
            val m = AMT.find(all) ?: return
            val amount = (m.groupValues[1].ifEmpty { m.groupValues[2] }).replace(",", "").toDoubleOrNull() ?: return
            if (amount <= 0 || amount > 50000) return
            // merchant: the line that isn't the amount line
            val merchant = (if (AMT.containsMatchIn(title)) text.lineSequence().firstOrNull { !AMT.containsMatchIn(it) } ?: "" else title)
                .replace(Regex("\\s+"), " ").trim().take(60).ifEmpty { "קנייה בארנק" }
            val card = CARD.find(all)?.groupValues?.get(1) ?: ""
            add(this, JSONObject().put("id", "${sbn.postTime}_${amount}").put("t", sbn.postTime).put("m", merchant).put("a", amount).put("c", card))
        } catch (e: Exception) {}
    }

    companion object {
        const val GMS = "com.google.android.gms"
        private val CARD = Regex("(?:••|\\*\\*|·{2}|…)\\s?(\\d{4})")
        val PKGS = setOf("com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user")
        private val AMT = Regex("₪\\s?([\\d,]+(?:\\.\\d{1,2})?)|([\\d,]+(?:\\.\\d{1,2})?)\\s?(?:₪|ILS|ש\"ח|ש״ח)")
        private val SKIP = Regex("declin|נדח|refund|החזר|failed|נכשל|added to|נוסף ל|verify|אימות", RegexOption.IGNORE_CASE)
        private fun prefs(c: Context) = c.getSharedPreferences("wallet", Context.MODE_PRIVATE)
        @Synchronized fun add(c: Context, o: JSONObject) {
            val a = JSONArray(prefs(c).getString("q", "[]")); for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == o.optString("id")) return
            a.put(o); val out = JSONArray(); val from = maxOf(0, a.length() - 100); for (i in from until a.length()) out.put(a.get(i))
            prefs(c).edit().putString("q", out.toString()).apply()
        }
        @Synchronized fun take(c: Context): String { val v = prefs(c).getString("q", "[]") ?: "[]"; prefs(c).edit().putString("q", "[]").apply(); return v }
        fun enabled(c: Context): Boolean {
            val flat = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(c, WalletListener::class.java).flattenToString()
            return flat.split(":").any { it == me }
        }
    }
}
