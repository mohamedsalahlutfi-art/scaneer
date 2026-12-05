package com.tvhub.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.concurrent.thread

/** Process-wide singletons shared by the service and the UI. */
object Hub {
    private var ready = false
    lateinit var store: Store
    lateinit var repo: PrayerRepo
    var server: HttpServer? = null

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        val app = ctx.applicationContext
        store = Store(app)
        repo = PrayerRepo(app, store)
        Adb.init(app)
        ready = true
    }

    @Synchronized
    fun startServer(ctx: Context) {
        if (server == null) {
            server = HttpServer(ctx.applicationContext, store, repo).also { it.start() }
        }
    }
}

/**
 * Foreground service: runs the control server (port 8765) and fires the adhan
 * when a prayer time arrives.
 */
class HubService : Service() {
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("hub", "TV Hub", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "hub")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("TV Hub شغّال")
            .setContentText("الريموت ومواقيت الصلاة")
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        Hub.startServer(this)
        startTicker()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    private fun startTicker() {
        if (running) return
        running = true
        thread(name = "tvhub-prayer", isDaemon = true) {
            val prefs = getSharedPreferences("fired", Context.MODE_PRIVATE)
            val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = Hub.repo.tz }
            while (running) {
                try {
                    val now = System.currentTimeMillis()
                    val times = Hub.repo.today()
                    if (times != null) {
                        for (k in Prayers.adhanKeys) {
                            val t = times[k] ?: continue
                            // fire within 2 minutes after the time, once per day per prayer
                            if (now >= t && now < t + 120_000 && Hub.store.adhanEnabled(k)) {
                                val mark = dayFmt.format(now) + k
                                if (!prefs.getBoolean(mark, false)) {
                                    prefs.edit().clear().putBoolean(mark, true).apply()
                                    Sound.playAdhan(this, Hub.store.adhanFile(k), "حان وقت صلاة ${Prayers.names[k]}")
                                }
                            }
                        }
                        Hub.repo.tomorrow() // keep tomorrow cached, covers Fajr after midnight
                    }
                } catch (_: Exception) {
                }
                try { Thread.sleep(15_000) } catch (_: InterruptedException) { return@thread }
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            try {
                context.startForegroundService(Intent(context, HubService::class.java))
            } catch (_: Exception) {
                // the launcher activity starts the service anyway when the TV boots into it
            }
        }
    }
}
