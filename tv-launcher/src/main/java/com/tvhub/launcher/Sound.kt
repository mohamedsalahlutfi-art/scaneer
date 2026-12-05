package com.tvhub.launcher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import java.io.File

/** Plays the adhan and internet radio. Adhan always wins over radio. */
object Sound {
    private var adhan: MediaPlayer? = null
    private var radio: MediaPlayer? = null

    @Volatile var adhanPlaying = false
    @Volatile var adhanLabel = ""
    @Volatile var radioPlaying = false
    @Volatile var radioName = ""
    @Volatile var radioError = ""

    fun adhanDir(ctx: Context): File = File(ctx.filesDir, "adhan").apply { mkdirs() }

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    @Synchronized
    fun playAdhan(ctx: Context, fileName: String?, label: String) {
        stopAdhan()
        stopRadio()
        val app = ctx.applicationContext
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attrs)
            val f = fileName?.let { File(adhanDir(app), it) }
            if (f != null && f.exists()) {
                mp.setDataSource(f.absolutePath)
            } else {
                val afd = app.resources.openRawResourceFd(R.raw.default_chime)
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
            }
            mp.setOnCompletionListener { stopAdhan() }
            mp.setOnErrorListener { _, _, _ -> stopAdhan(); true }
            mp.prepare()
            mp.start()
            adhan = mp
            adhanPlaying = true
            adhanLabel = label
        } catch (e: Exception) {
            try { mp.release() } catch (_: Exception) {}
            adhanPlaying = false
        }
    }

    @Synchronized
    fun stopAdhan() {
        try { adhan?.stop() } catch (_: Exception) {}
        try { adhan?.release() } catch (_: Exception) {}
        adhan = null
        adhanPlaying = false
        adhanLabel = ""
    }

    @Synchronized
    fun playRadio(ctx: Context, name: String, url: String) {
        stopRadio()
        radioError = ""
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attrs)
            mp.setDataSource(url)
            mp.setOnPreparedListener { it.start(); radioPlaying = true }
            mp.setOnErrorListener { _, what, extra ->
                radioError = "تعذّر تشغيل المحطة ($what/$extra)"
                stopRadio(); true
            }
            mp.prepareAsync()
            radio = mp
            radioName = name
        } catch (e: Exception) {
            radioError = e.message ?: "خطأ"
            try { mp.release() } catch (_: Exception) {}
        }
    }

    @Synchronized
    fun stopRadio() {
        try { radio?.stop() } catch (_: Exception) {}
        try { radio?.release() } catch (_: Exception) {}
        radio = null
        radioPlaying = false
        radioName = ""
    }

    fun setVolume(ctx: Context, delta: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI
        )
    }
}
