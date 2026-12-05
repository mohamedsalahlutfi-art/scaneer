package com.tvhub.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val gold = Color.parseColor("#E8C468")
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var clock: TextView
    private lateinit var dateLine: TextView
    private lateinit var hijriLine: TextView
    private lateinit var nextName: TextView
    private lateinit var nextCount: TextView
    private lateinit var adhanBar: LinearLayout
    private lateinit var adhanText: TextView
    private lateinit var stopBtn: TextView
    private lateinit var apps: GridLayout
    private val prayerName = HashMap<String, TextView>()
    private val prayerTime = HashMap<String, TextView>()
    private val prayerCard = HashMap<String, LinearLayout>()

    @Volatile private var times: Map<String, Long>? = null
    @Volatile private var next: NextPrayer? = null
    private var tick = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Hub.init(this)
        startForegroundService(Intent(this, HubService::class.java))
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        loadApps()
        refreshData()
        ui.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(ticker)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* this is the home screen */ }

    // ------------------------------------------------------------------ UI

    private fun card(radius: Int = 18, fill: Int = Color.parseColor("#22FFFFFF")) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat(); setColor(fill)
    }

    private fun focusBg(radius: Int = 18): StateListDrawable = StateListDrawable().apply {
        val on = GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat(); setColor(Color.parseColor("#44E8C468")); setStroke(dp(3), gold)
        }
        addState(intArrayOf(android.R.attr.state_focused), on)
        addState(intArrayOf(), card(radius))
    }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        this.text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun focusable(v: View) {
        v.isFocusable = true
        v.isClickable = true
        v.setOnFocusChangeListener { view, has ->
            view.animate().scaleX(if (has) 1.07f else 1f).scaleY(if (has) 1.07f else 1f).setDuration(120).start()
        }
    }

    private fun buildUi(): View {
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#0C1030"), Color.parseColor("#2A1A4C"))
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(48), dp(28), dp(48), dp(20))
        }

        // ---- header: clock + dates (start side) | next prayer (end side)
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clock = text("--:--", 54f, Color.WHITE, true)
        dateLine = text("", 18f, Color.parseColor("#CCFFFFFF"))
        hijriLine = text("", 16f, gold)
        left.addView(clock); left.addView(dateLine); left.addView(hijriLine)
        header.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val nextBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = card(22, Color.parseColor("#33E8C468")); setPadding(dp(28), dp(14), dp(28), dp(14))
        }
        nextBox.addView(text("الصلاة القادمة", 15f, Color.parseColor("#CCFFFFFF")))
        nextName = text("--", 30f, gold, true)
        nextCount = text("--:--:--", 22f, Color.WHITE)
        nextBox.addView(nextName); nextBox.addView(nextCount)
        header.addView(nextBox)
        root.addView(header)

        // ---- adhan bar (hidden until the adhan plays)
        adhanBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = card(16, Color.parseColor("#CC1B7F4C")); setPadding(dp(20), dp(10), dp(20), dp(10))
            visibility = View.GONE
        }
        adhanText = text("", 20f, Color.WHITE, true)
        stopBtn = text("إيقاف الأذان", 18f, Color.WHITE, true).apply {
            background = focusBg(12); setPadding(dp(20), dp(8), dp(20), dp(8)); focusable(this)
            setOnClickListener { Sound.stopAdhan(); adhanBar.visibility = View.GONE }
        }
        adhanBar.addView(adhanText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        adhanBar.addView(stopBtn)
        root.addView(adhanBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // ---- prayer strip
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; weightSum = 6f }
        Prayers.keys.forEach { k ->
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = card(16); setPadding(dp(6), dp(10), dp(6), dp(10))
            }
            val n = text(Prayers.names[k]!!, 16f, Color.parseColor("#CCFFFFFF"))
            val t = text("--:--", 22f, Color.WHITE, true)
            c.addView(n); c.addView(t)
            prayerName[k] = n; prayerTime[k] = t; prayerCard[k] = c
            strip.addView(c, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(5), 0, dp(5), 0) })
        }
        root.addView(strip, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        // ---- apps grid
        root.addView(text("التطبيقات", 18f, gold, true), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        val scroll = ScrollView(this).apply { isFillViewport = false }
        apps = GridLayout(this).apply { columnCount = 6 }
        scroll.addView(apps)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(6) })

        // ---- bottom bar
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun btn(label: String, onClick: () -> Unit) {
            val b = text(label, 17f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER; background = focusBg(14); setPadding(dp(22), dp(10), dp(22), dp(10)); focusable(this)
                setOnClickListener { onClick() }
            }
            bar.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, dp(8), 0) })
        }
        btn("الراديو") { showRadio() }
        btn("رمز الاقتران") { showPin() }
        btn("تحديث المواقيت") { refreshData(true) }
        btn("إعدادات الشاشة") { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        return root
    }

    // ------------------------------------------------------------------ apps

    private fun loadApps() {
        apps.removeAllViews()
        val pm = packageManager
        val seen = HashSet<String>()
        val list = ArrayList<Triple<String, String, Intent>>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0).forEach { ri ->
                val pkg = ri.activityInfo.packageName
                if (pkg != packageName && seen.add(pkg)) {
                    val i = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
                    if (i != null) list.add(Triple(pkg, ri.loadLabel(pm).toString(), i))
                }
            }
        }
        list.sortBy { it.second.lowercase() }
        list.forEach { (_, label, intent) ->
            val icon = pm.getApplicationIcon(intent.component!!.packageName)
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = focusBg(); setPadding(dp(8), dp(14), dp(8), dp(10)); focusable(this)
                setOnClickListener { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            tile.addView(ImageView(this).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(64), dp(64)))
            tile.addView(text(label, 14f).apply {
                gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f))
            lp.width = 0; lp.setMargins(dp(5), dp(5), dp(5), dp(5))
            apps.addView(tile, lp)
        }
    }

    // ------------------------------------------------------------------ data + clock

    private fun refreshData(toast: Boolean = false) {
        thread {
            val t = Hub.repo.today()
            val n = Hub.repo.next(System.currentTimeMillis())
            times = t; next = n
            if (toast) ui.post {
                Toast.makeText(this, if (t != null) "تم تحديث المواقيت" else "تعذّر الاتصال بالإنترنت", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val tz = TimeZone.getTimeZone("Asia/Dubai")
            clock.text = SimpleDateFormat("hh:mm:ss a", Locale("ar")).apply { timeZone = tz }.format(Date(now))
            dateLine.text = SimpleDateFormat("EEEE d MMMM yyyy", Locale("ar")).apply { timeZone = tz }.format(Date(now))
            hijriLine.text = try {
                android.icu.text.SimpleDateFormat("d MMMM y", android.icu.util.ULocale("ar@calendar=islamic-umalqura"))
                    .apply { timeZone = android.icu.util.TimeZone.getTimeZone("Asia/Dubai") }.format(Date(now)) + " هـ"
            } catch (_: Throwable) { "" }

            var n = next
            if (n != null && n.atMillis <= now) { refreshData(); n = null }
            if (n != null) {
                val s = (n.atMillis - now) / 1000
                nextName.text = Prayers.names[n.key]
                nextCount.text = "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
            } else {
                nextName.text = "--"; nextCount.text = "جاري التحميل…"
            }
            val t = times
            Prayers.keys.forEach { k ->
                prayerTime[k]!!.text = t?.get(k)?.let { Hub.repo.fmt(it) } ?: "--:--"
                val hot = n?.key == k
                prayerCard[k]!!.background = card(16, if (hot) Color.parseColor("#55E8C468") else Color.parseColor("#22FFFFFF"))
                prayerTime[k]!!.setTextColor(if (hot) gold else Color.WHITE)
            }
            if (Sound.adhanPlaying) {
                if (adhanBar.visibility != View.VISIBLE) { adhanBar.visibility = View.VISIBLE; stopBtn.requestFocus() }
                adhanText.text = Sound.adhanLabel
            } else adhanBar.visibility = View.GONE

            if (++tick % 30 == 0) refreshData()
            ui.postDelayed(this, 1000)
        }
    }

    // ------------------------------------------------------------------ dialogs

    private fun localIp(): String {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) for (a in ni.inetAddresses)
                if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) return a.hostAddress ?: ""
        } catch (_: Exception) {}
        return "?"
    }

    private fun showPin() {
        val pin = Hub.store.pin
        val msg = "افتح من الموبايل (نفس الواي فاي):\nhttp://${localIp()}:8765\n\nرمز الاقتران:  $pin"
        AlertDialog.Builder(this).setTitle("اقتران الريموت").setMessage(msg)
            .setPositiveButton("تمام", null)
            .setNeutralButton("رمز جديد (وفصل كل الأجهزة)") { _, _ -> Hub.store.revokeAll(); Hub.store.newPin(); showPin() }
            .show()
    }

    private fun showRadio() {
        val st = Hub.store.stations()
        val names = ArrayList<String>()
        for (i in 0 until st.length()) names.add(st.getJSONObject(i).getString("name"))
        if (Sound.radioPlaying) names.add("إيقاف الراديو")
        AlertDialog.Builder(this).setTitle("الراديو").setItems(names.toTypedArray()) { _, which ->
            if (which >= st.length()) Sound.stopRadio()
            else st.getJSONObject(which).let { Sound.playRadio(this, it.getString("name"), it.getString("url")) }
        }.show()
    }
}
