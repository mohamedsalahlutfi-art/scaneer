package com.tvhub.launcher

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object Prayers {
    val keys = listOf("fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha")
    val names = mapOf(
        "fajr" to "الفجر", "sunrise" to "الشروق", "dhuhr" to "الظهر",
        "asr" to "العصر", "maghrib" to "المغرب", "isha" to "العشاء"
    )
    val apiKeys = mapOf(
        "fajr" to "Fajr", "sunrise" to "Sunrise", "dhuhr" to "Dhuhr",
        "asr" to "Asr", "maghrib" to "Maghrib", "isha" to "Isha"
    )
    /** Prayers that have an adhan (everything except sunrise). */
    val adhanKeys = keys.filter { it != "sunrise" }
}

data class NextPrayer(val key: String, val atMillis: Long)

/**
 * Prayer times from the Aladhan API for the saved location (default: Ras Al Khaimah),
 * cached per day. Per-prayer minute offsets let you match the official UAE timetable.
 */
class PrayerRepo(ctx: Context, private val store: Store) {
    private val cache = ctx.applicationContext.getSharedPreferences("prayer_cache", Context.MODE_PRIVATE)
    val tz: TimeZone = TimeZone.getTimeZone("Asia/Dubai")

    private fun dayKey(cal: Calendar): String =
        SimpleDateFormat("dd-MM-yyyy", Locale.US).apply { timeZone = tz }.format(cal.time)

    /** After a failed download, don't retry for a minute (keeps the HTTP threads from piling up offline). */
    @Volatile private var failedAt = 0L

    private fun cacheKey(day: String) = "d_${day}_${store.lat}_${store.lng}_${store.method}"

    /** Raw HH:mm strings for a day, from cache or network. Blocking: call off the main thread. */
    private fun rawDay(cal: Calendar): Map<String, String>? {
        val day = dayKey(cal)
        val ck = cacheKey(day)
        cache.getString(ck, null)?.let { return parse(JSONObject(it)) }
        if (System.currentTimeMillis() - failedAt < 60_000) return null
        return try {
            val url = "https://api.aladhan.com/v1/timings/$day?latitude=${store.lat}&longitude=${store.lng}" +
                    "&method=${store.method}&timezonestring=Asia/Dubai"
            val body = Net.getString(url)
            val timings = JSONObject(body).getJSONObject("data").getJSONObject("timings")
            val out = JSONObject()
            Prayers.keys.forEach { k -> out.put(k, timings.getString(Prayers.apiKeys[k]!!).take(5)) }
            val e = cache.edit()
            // keep the cache small: drop entries from other days
            cache.all.keys.filter { it.startsWith("d_") && it != ck }.forEach { e.remove(it) }
            e.putString(ck, out.toString()).apply()
            parse(out)
        } catch (e: Exception) {
            failedAt = System.currentTimeMillis()
            null
        }
    }

    private fun parse(o: JSONObject): Map<String, String> =
        Prayers.keys.associateWith { o.getString(it) }

    /** Epoch millis for each prayer on the given day, offsets applied. Null if no data. */
    fun times(cal: Calendar): Map<String, Long>? {
        val raw = rawDay(cal) ?: return null
        val base = Calendar.getInstance(tz).apply {
            timeInMillis = cal.timeInMillis
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        return raw.mapValues { (k, hm) ->
            val (h, m) = hm.split(":").map { it.trim().toInt() }
            (base.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m)
                add(Calendar.MINUTE, store.offset(k))
            }.timeInMillis
        }
    }

    fun today(): Map<String, Long>? = times(Calendar.getInstance(tz))

    fun tomorrow(): Map<String, Long>? =
        times(Calendar.getInstance(tz).apply { add(Calendar.DAY_OF_MONTH, 1) })

    /** Next prayer (sunrise excluded) after [now]. */
    fun next(now: Long): NextPrayer? {
        val t = today()
        if (t != null) {
            Prayers.adhanKeys.forEach { k -> t[k]?.let { if (it > now) return NextPrayer(k, it) } }
        }
        val tm = tomorrow() ?: return null
        return tm["fajr"]?.let { NextPrayer("fajr", it) }
    }

    fun fmt(millis: Long): String =
        SimpleDateFormat("hh:mm", Locale.US).apply { timeZone = tz }.format(millis)
}
