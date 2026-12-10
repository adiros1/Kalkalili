package com.adir.kalkalili

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// בודק ברקע (כל ~3 שעות) אם נכנסו תנועות חדשות לגיליון, ושולח התראות:
// חריגה בקטגוריה, יום משכורת, וסיכום שבועי ביום ראשון
class SyncWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(3, TimeUnit.HOURS).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("kalkalili-sync", ExistingPeriodicWorkPolicy.KEEP, req)
        }
        fun key(o: JSONObject) = o.optString("date") + "|" + (o.optDouble("amount") * 100).roundToLong() + "|" + o.optString("description").trim()
    }

    override fun doWork(): Result {
        val c = applicationContext
        val p = Geo.prefs(c)
        val b = try { JSONObject(p.getString("brain", "{}")) } catch (e: Exception) { return Result.success() }
        val url = b.optString("url"); if (url.isEmpty()) return Result.success()
        val notifyOn = b.optBoolean("notify", true)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val quiet = hour >= 23 || hour < 8   // בלילה לא מפריעים - ההתראה תגיע בבוקר

        val txs: JSONArray = try {
            val full = url + (if (url.contains("?")) "&" else "?") + "token=" + URLEncoder.encode(b.optString("token"), "UTF-8")
            val con = URL(full).openConnection() as HttpURLConnection
            con.instanceFollowRedirects = true; con.connectTimeout = 20000; con.readTimeout = 30000
            val text = con.inputStream.bufferedReader().readText()
            JSONObject(text).optJSONArray("transactions") ?: JSONArray()
        } catch (e: Exception) { return Result.retry() }

        val seen = HashSet<String>(); try { val a = JSONArray(p.getString("seen", "[]")); for (i in 0 until a.length()) seen.add(a.getString(i)) } catch (e: Exception) {}
        val fresh = (0 until txs.length()).map { txs.getJSONObject(it) }.filter { !seen.contains(key(it)) }
        p.edit().putLong("lastSync", System.currentTimeMillis()).apply()
        if (fresh.isEmpty() || quiet) { weekly(c, b, txs, quiet); daily(c, b, txs, quiet); planned(c, b, quiet); BudgetWidget.update(c); return Result.success() }

        val cycleStart = b.optString("cycleStart")
        val cycleEnd = b.optString("cycleEnd")
        val map = b.optJSONObject("map") ?: JSONObject()
        val budgets = b.optJSONObject("budgets") ?: JSONObject()
        val cardRx = Regex(b.optString("cardRx", "כאל|ישראכרט"))
        val skip = (b.optJSONArray("skipCats") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val e = p.edit()
        var extraTotal = p.getFloat("extra_total_$cycleStart", 0f).toDouble()
        for (t in fresh) {
            val amt = t.optDouble("amount")
            val desc = t.optString("description").trim()
            val date = t.optString("date")
            val acc = t.optString("account")
            if (amt > 0 && acc.contains("-") && amt >= 1000 && notifyOn) {
                // יום משכורת / הכנסה גדולה לבנק
                Geo.show(c, 7001, "💰 נכנסו " + BudgetWidget.ils(amt) + " לחשבון", b.optString("paydayBody", "זה הרגע לחלק את הכסף לפני שהוא מתפזר."))
            }
            if (amt >= 0 || date < cycleStart || date > cycleEnd) continue
            if (acc.contains("-") && cardRx.containsMatchIn(desc)) continue   // חיוב חודשי של כרטיס - כבר נספר בעסקאות עצמן
            val cat = map.optString(desc, "")
            if (cat.isNotEmpty() && skip.contains(cat)) continue
            extraTotal += -amt
            val bud = budgets.optJSONObject(cat) ?: continue
            val k = "extra_${cycleStart}_$cat"
            val add = p.getFloat(k, 0f) + (-amt).toFloat(); e.putFloat(k, add)
            val spent = bud.optDouble("spent") + add
            val lim = bud.optDouble("b")
            if (lim <= 0 || !notifyOn) continue
            val pct = spent / lim * 100
            for (th in intArrayOf(100, 80)) {
                val flag = "flag_${cycleStart}_${cat}_$th"
                if (pct >= th && !p.getBoolean(flag, false)) {
                    e.putBoolean(flag, true)
                    val daysLeft = BudgetWidget.daysBetween(BudgetWidget.today(), cycleEnd) + 1
                    val icon = bud.optString("e", "📌")
                    if (th == 100) Geo.show(c, 7100 + cat.hashCode() % 500, "🛑 $icon $cat: עברת את התקציב",
                        "הוצאת ${BudgetWidget.ils(spent)} מתוך ${BudgetWidget.ils(lim)}, ועוד $daysLeft ימים למחזור. מה שנוסף כאן יורד מקטגוריות אחרות.")
                    else Geo.show(c, 7600 + cat.hashCode() % 500, "⚠️ $icon $cat: ${pct.roundToInt()}% מהתקציב",
                        "נשארו ${BudgetWidget.ils(lim - spent)} ל$cat, ועוד $daysLeft ימים למחזור. לאט 🙏")
                    break
                }
            }
        }
        e.putFloat("extra_total_$cycleStart", extraTotal.toFloat())
        val all = JSONArray(); seen.forEach { all.put(it) }; fresh.forEach { all.put(key(it)) }
        e.putString("seen", all.toString()).apply()
        weekly(c, b, txs, quiet)
        daily(c, b, txs, quiet)
        planned(c, b, quiet)
        BudgetWidget.update(c)
        return Result.success()
    }

    // סיכום שבועי - ביום ראשון, פעם אחת
    private fun weekly(c: Context, b: JSONObject, txs: JSONArray, quiet: Boolean) {
        val cal = Calendar.getInstance()
        if (quiet || cal.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY || cal.get(Calendar.HOUR_OF_DAY) < 9 || !b.optBoolean("notify", true)) return
        val p = Geo.prefs(c); val wk = cal.get(Calendar.YEAR) * 100 + cal.get(Calendar.WEEK_OF_YEAR)
        if (p.getInt("weekly", 0) == wk) return
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val from = f.format(java.util.Date(System.currentTimeMillis() - 7 * 86400000L))
        val map = b.optJSONObject("map") ?: JSONObject(); val cardRx = Regex(b.optString("cardRx", "כאל|ישראכרט"))
        val skip = (b.optJSONArray("skipCats") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        var sum = 0.0; val byCat = HashMap<String, Double>(); var n = 0
        for (i in 0 until txs.length()) { val t = txs.getJSONObject(i); val amt = t.optDouble("amount"); val d = t.optString("description").trim()
            if (amt >= 0 || t.optString("date") < from) continue
            if (t.optString("account").contains("-") && cardRx.containsMatchIn(d)) continue
            val cat = map.optString(d, "אחר"); if (skip.contains(cat)) continue
            sum += -amt; n++; byCat[cat] = (byCat[cat] ?: 0.0) - amt }
        if (n == 0) return
        val top = byCat.entries.sortedByDescending { it.value }.take(2).joinToString(" · ") { it.key + " " + BudgetWidget.ils(it.value) }
        val avg = b.optDouble("weekAvg", 0.0)
        val vs = if (avg > 0) (if (sum > avg * 1.1) " - ${((sum / avg - 1) * 100).roundToInt()}% מעל שבוע ממוצע" else if (sum < avg * 0.9) " - ${((1 - sum / avg) * 100).roundToInt()}% מתחת לשבוע ממוצע 👏" else " - בדיוק בממוצע") else ""
        Geo.show(c, 7900, "📊 השבוע שלך: " + BudgetWidget.ils(sum) + vs, "הכי הרבה: $top.\n" + b.optString("weeklyTip", "פתח את כלכלילי לראות את הפירוט."), "roast")
        p.edit().putInt("weekly", wk).apply()
    }

    // ישורת אחרונה במצב לחוץ - פידבק כל בוקר על אתמול + כמה מותר היום
    private fun daily(c: Context, b: JSONObject, txs: JSONArray, quiet: Boolean) {
        val ec = b.optJSONObject("ec") ?: return
        val cal = Calendar.getInstance()
        if (quiet || cal.get(Calendar.HOUR_OF_DAY) < 13 || !b.optBoolean("notify", true)) return
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val today = f.format(cal.time)
        val y = f.format(java.util.Date(cal.timeInMillis - 86400000L))
        val from = ec.optString("from")
        val end = ec.optString("end")
        if (y < from || y > end) return
        val p = Geo.prefs(c)
        if (p.getString("ecDay", "") == today) return
        val cats = ec.optJSONObject("cats") ?: return
        val map = b.optJSONObject("map") ?: JSONObject()
        val cardRx = Regex(b.optString("cardRx", "כאל|ישראכרט"))
        var ySum = 0.0
        var before = 0.0
        for (i in 0 until txs.length()) {
            val t = txs.getJSONObject(i)
            val amt = t.optDouble("amount")
            val d = t.optString("description").trim()
            val date = t.optString("date")
            if (amt >= 0 || date < from || date >= today) continue
            if (t.optString("account").contains("-") && cardRx.containsMatchIn(d)) continue
            if (!cats.has(map.optString(d, ""))) continue
            before += -amt
            if (date == y) ySum += -amt
        }
        // קניות שנרשמו ידנית באפליקציה ועוד לא נקלטו (אם כבר נקלטו - לא סופרים פעמיים)
        val pend = b.optJSONArray("pend") ?: JSONArray()
        for (i in 0 until pend.length()) {
            val o = pend.getJSONObject(i)
            val pa = o.optDouble("amount")
            val pd = o.optString("date")
            if (pd < from || pd >= today || !cats.has(o.optString("cat"))) continue
            var matched = false
            for (j in 0 until txs.length()) {
                val t = txs.getJSONObject(j)
                if (t.optString("account").contains("-")) continue
                val dd = t.optString("date")
                if (Math.abs(-t.optDouble("amount") - pa) <= maxOf(1.0, pa * 0.02) && dd >= addDays(pd, -2) && dd <= addDays(pd, 4)) { matched = true; break }
            }
            if (matched) continue
            before += pa
            if (pd == y) ySum += pa
        }
        val per = ec.optDouble("per", 0.0)
        val all = ec.optDouble("all", 0.0)
        if (y == end) {
            val ok = before <= all
            Geo.show(c, 7950, if (ok) "🏆 עמדת ביעד של הישורת האחרונה!" else "🏁 הישורת האחרונה נגמרה",
                "הוצאת " + BudgetWidget.ils(before) + " מתוך " + BudgetWidget.ils(all) + " שתכננו. פתח את כלכלילי לסיכום.")
        } else {
            val daysLeft = ((f.parse(end)!!.time - f.parse(today)!!.time) / 86400000L + 1).coerceAtLeast(1)
            val allow = ((all - before).coerceAtLeast(0.0)) / daysLeft
            val title = when {
                ySum == 0.0 -> "🤔 אתמול: לא נקלטו הוצאות"
                ySum <= per + 1 -> "✅ אתמול: " + BudgetWidget.ils(ySum) + " - בתוך היעד"
                else -> "⚠️ אתמול: " + BudgetWidget.ils(ySum) + " - " + BudgetWidget.ils(ySum - per) + " מעל היעד"
            }
            val body = (if (ySum == 0.0) "אם קנית בדיירקט - זה נקלט באיחור. אפשר להוסיף ידנית באפליקציה. " else "") + "היום מותר עד " + BudgetWidget.ils(allow) + " ב" + cats.keys().asSequence().toList().joinToString(", ") + "." + (if (allow < per * 0.5) " יום בלי הוצאות יחזיר אותך למסלול 💪" else "")
            Geo.show(c, 7950, title, body)
        }
        p.edit().putString("ecDay", today).apply()
    }

    private fun addDays(d: String, n: Int): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        return try { f.format(java.util.Date(f.parse(d)!!.time + n * 86400000L)) } catch (e: Exception) { d }
    }

    // התראות שהאפליקציה תכננה מראש (סיכום מחזור, חיוב גדול מחר, מסגרת, החזר שלא הגיע) - כל אחת פעם אחת, מהתאריך שלה
    private fun planned(c: Context, b: JSONObject, quiet: Boolean) {
        val a = b.optJSONArray("pushes") ?: return
        val cal = Calendar.getInstance()
        if (quiet || cal.get(Calendar.HOUR_OF_DAY) < 9 || !b.optBoolean("notify", true)) return
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(cal.time)
        val p = Geo.prefs(c)
        val sent = HashSet<String>()
        try { val s = JSONArray(p.getString("pushSent", "[]")); for (i in 0 until s.length()) sent.add(s.getString(i)) } catch (e: Exception) {}
        var n = 0
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val id = o.optString("id")
            if (id.isEmpty() || sent.contains(id)) continue
            if (o.optString("at") > today) continue
            if (o.optString("until", "9999") < today) { sent.add(id); continue }
            if (n >= 2) break
            Geo.show(c, 8000 + (id.hashCode() and 0xFFF), o.optString("title"), o.optString("body"), o.optString("open"))
            sent.add(id); n++
        }
        val keep = JSONArray(); sent.toList().takeLast(200).forEach { keep.put(it) }
        p.edit().putString("pushSent", keep.toString()).apply()
    }
}
