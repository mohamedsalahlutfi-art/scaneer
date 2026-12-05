package com.tvhub.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/** Small wrapper over SharedPreferences: pairing, prayer settings, radio stations. */
class Store(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("hub", Context.MODE_PRIVATE)

    // ---- location (Ras Al Khaimah by default) ----
    val city: String get() = sp.getString("city", "رأس الخيمة")!!
    var lat: Double
        get() = sp.getString("lat", "25.7895")!!.toDouble()
        set(v) = sp.edit().putString("lat", v.toString()).apply()
    var lng: Double
        get() = sp.getString("lng", "55.9432")!!.toDouble()
        set(v) = sp.edit().putString("lng", v.toString()).apply()
    var method: Int
        get() = sp.getInt("method", 16)
        set(v) = sp.edit().putInt("method", v).apply()

    // ---- pairing ----
    val pin: String
        @Synchronized get() {
            var p = sp.getString("pin", null)
            if (p == null) p = newPin()
            return p
        }

    @Synchronized
    fun newPin(): String {
        val p = "%06d".format(SecureRandom().nextInt(1_000_000))
        sp.edit().putString("pin", p).apply()
        return p
    }

    @Synchronized
    fun addToken(t: String) {
        val s = sp.getStringSet("tokens", emptySet())!!.toMutableSet()
        s.add(t)
        sp.edit().putStringSet("tokens", s).apply()
    }

    @Synchronized
    fun hasToken(t: String?): Boolean = t != null && sp.getStringSet("tokens", emptySet())!!.contains(t)

    @Synchronized
    fun revokeAll() = sp.edit().remove("tokens").apply()

    // ---- prayer settings ----
    fun offset(p: String): Int = sp.getInt("off_$p", 0)
    fun setOffset(p: String, v: Int) = sp.edit().putInt("off_$p", v.coerceIn(-30, 30)).apply()

    fun adhanEnabled(p: String): Boolean = sp.getBoolean("on_$p", p != "sunrise")
    fun setAdhanEnabled(p: String, v: Boolean) = sp.edit().putBoolean("on_$p", v).apply()

    /** File name inside the adhan folder, or null for the built-in chime. */
    fun adhanFile(p: String): String? = sp.getString("file_$p", null)
    fun setAdhanFile(p: String, f: String?) {
        val e = sp.edit()
        if (f == null) e.remove("file_$p") else e.putString("file_$p", f)
        e.apply()
    }

    var updateRepo: String
        get() = sp.getString("repo", "mohamedsalahlutfi-art/scaneer")!!
        set(v) = sp.edit().putString("repo", v).apply()

    // ---- radio ----
    private val defaultStations = listOf(
        "إذاعة القرآن الكريم - القاهرة" to "https://stream.radiojar.com/8s5u5tpdtwzuv",
        "مشاري العفاسي" to "https://backup.qurango.net/radio/mishary_alafasi",
        "ماهر المعيقلي" to "https://backup.qurango.net/radio/maher_al_muaiqly",
        "عبدالباسط عبدالصمد - مجوّد" to "https://backup.qurango.net/radio/abdulbasit_abdulsamad_mojawwad",
        "تراتيل" to "https://qurango.net/radio/tarateel",
        "BBC عربي" to "https://stream.live.vc.bbcmedia.co.uk/bbc_arabic_radio"
    )

    fun stations(): JSONArray {
        val raw = sp.getString("stations", null)
        if (raw != null) return JSONArray(raw)
        val a = JSONArray()
        defaultStations.forEach { (n, u) -> a.put(JSONObject().put("name", n).put("url", u)) }
        return a
    }

    fun addStation(name: String, url: String) {
        val a = stations()
        a.put(JSONObject().put("name", name).put("url", url))
        sp.edit().putString("stations", a.toString()).apply()
    }

    fun removeStation(index: Int) {
        val a = stations()
        val out = JSONArray()
        for (i in 0 until a.length()) if (i != index) out.put(a.get(i))
        sp.edit().putString("stations", out.toString()).apply()
    }
}
