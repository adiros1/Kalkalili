package com.adir.kalkalili

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

// ווידג'ט: מותר להוציא היום · נשאר במחזור · עו"ש
class BudgetWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { update(c) }

    companion object {
        fun ils(v: Double): String { val n = Math.abs(v).roundToInt(); return (if (v < 0) "-" else "") + "₪" + String.format(Locale.US, "%,d", n) }
        fun daysBetween(a: String, b: String): Int {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            return (((f.parse(b)!!.time - f.parse(a)!!.time) / 86400000.0).roundToInt())
        }
        fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        fun update(c: Context) {
            val p = Geo.prefs(c)
            val b = try { JSONObject(p.getString("brain", "{}")) } catch (e: Exception) { JSONObject() }
            val v = RemoteViews(c.packageName, R.layout.widget)
            val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            v.setOnClickPendingIntent(R.id.w_root, open)
            if (b.has("varLeft")) {
                val t = today()
                val end = b.optString("cycleEnd", t)
                val extra = p.getFloat("extra_total_" + b.optString("cycleStart"), 0f).toDouble()
                val left = b.optDouble("varLeft", 0.0) - extra
                // הוצאות שכבר נספרו ביום שבו האפליקציה סונכרנה - לא נספרות שוב
                val daysLeft = max(daysBetween(t, end) + 1, 1)
                val perDay = max(left, 0.0) / daysLeft
                if (left <= 0) {
                    v.setTextViewText(R.id.w_label, "🛑 התקציב המשתנה נגמר")
                    v.setTextViewText(R.id.w_today, "₪0"); v.setTextColor(R.id.w_today, 0xFFFF6B7A.toInt())
                } else {
                    v.setTextViewText(R.id.w_label, "💚 מותר להוציא היום")
                    v.setTextViewText(R.id.w_today, ils(perDay)); v.setTextColor(R.id.w_today, 0xFF34D399.toInt())
                }
                v.setTextViewText(R.id.w_left, "נשאר במחזור: " + ils(left))
                if (b.has("balance") && !b.isNull("balance")) {
                    val bal = b.optDouble("balance")
                    v.setTextViewText(R.id.w_bal, "עו\"ש " + ils(bal)); v.setTextColor(R.id.w_bal, if (bal < 0) 0xFFFF6B7A.toInt() else 0xFFEEF2FA.toInt())
                }
                val upd = p.getLong("lastSync", 0)
                v.setTextViewText(R.id.w_upd, if (upd > 0) "עודכן " + SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(upd)) + " · $daysLeft ימים עד ${end.substring(8)}/${end.substring(5, 7)}" else "")
            }
            val m = AppWidgetManager.getInstance(c)
            m.updateAppWidget(ComponentName(c, BudgetWidget::class.java), v)
        }
    }
}
