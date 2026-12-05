package com.tvhub.launcher

import android.content.Context
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File

/**
 * The launcher talks to the TV's own adbd on 127.0.0.1:5555 (needs "MiTV Adb debugging" on).
 * That is what lets us press D-pad/Home/Back keys, launch apps from the background and
 * silently install APKs, even when the request comes from an iPhone.
 *
 * The first time, the TV shows a "Allow USB debugging?" dialog for this app's key: tick
 * "Always allow" once.
 */
object Adb {
    @Volatile var lastError: String? = null
    private var appCtx: Context? = null
    private var dadb: Dadb? = null

    val keycodes = mapOf(
        "up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23,
        "back" to 4, "home" to 3, "menu" to 82, "settings" to 176,
        "vol_up" to 24, "vol_down" to 25, "mute" to 164,
        "play_pause" to 85, "stop" to 86, "next" to 87, "prev" to 88,
        "rewind" to 89, "ff" to 90, "power" to 26, "apps" to 284,
        "ch_up" to 166, "ch_down" to 167, "info" to 165, "guide" to 172
    )

    fun init(ctx: Context) { appCtx = ctx.applicationContext }

    @Synchronized
    private fun conn(): Dadb {
        dadb?.let { return it }
        val ctx = appCtx ?: throw IllegalStateException("Adb not initialised")
        val priv = File(ctx.filesDir, "adbkey")
        val pub = File(ctx.filesDir, "adbkey.pub")
        if (!priv.exists() || !pub.exists()) AdbKeyPair.generate(priv, pub)
        val kp = AdbKeyPair.read(priv, pub)
        return Dadb.create("127.0.0.1", 5555, kp).also { dadb = it }
    }

    /** Runs a shell command on the TV. Returns output, or null if ADB is not reachable. */
    @Synchronized
    fun shell(cmd: String): String? = try {
        val r = conn().shell(cmd)
        lastError = null
        r.allOutput
    } catch (e: Exception) {
        lastError = e.message ?: e.javaClass.simpleName
        try { dadb?.close() } catch (_: Exception) {}
        dadb = null
        null
    }

    fun connected(): Boolean = shell("echo ok")?.trim() == "ok"

    fun key(name: String): Boolean {
        val code = keycodes[name] ?: return false
        return shell("input keyevent $code") != null
    }

    fun text(s: String): Boolean {
        // input text needs %s for spaces and escaping of shell metacharacters
        val safe = s.replace("\\", "\\\\").replace("'", "'\\''").replace(" ", "%s")
        return shell("input text '$safe'") != null
    }

    @Synchronized
    fun install(file: File): Boolean = try {
        conn().install(file)
        lastError = null
        true
    } catch (e: Exception) {
        lastError = e.message ?: e.javaClass.simpleName
        try { dadb?.close() } catch (_: Exception) {}
        dadb = null
        false
    }
}
