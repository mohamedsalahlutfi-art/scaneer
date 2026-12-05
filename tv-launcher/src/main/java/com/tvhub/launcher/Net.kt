package com.tvhub.launcher

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object Net {
    private const val UA = "TVHub/1.0"

    /** Opens a connection, following redirects by hand (also across http -> https). */
    private fun open(url: String, maxRedirects: Int = 6): HttpURLConnection {
        var u = url
        repeat(maxRedirects) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", UA)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IllegalStateException("redirect without Location")
                u = URL(URL(u), loc).toString()
                c.disconnect()
            } else {
                if (code !in 200..299) {
                    c.disconnect()
                    throw IllegalStateException("HTTP $code")
                }
                return c
            }
        }
        throw IllegalStateException("too many redirects")
    }

    fun getString(url: String): String {
        val c = open(url)
        try {
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Downloads to [dest]. Aborts if larger than [maxBytes]. Returns bytes written. */
    fun download(url: String, dest: File, maxBytes: Long, onProgress: ((Long, Long) -> Unit)? = null): Long {
        val c = open(url)
        try {
            val total = c.contentLengthLong
            if (total > maxBytes) throw IllegalStateException("الملف كبير (${total / 1_000_000} MB)")
            dest.parentFile?.mkdirs()
            var written = 0L
            FileOutputStream(dest).use { out ->
                c.inputStream.use { inp ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        written += n
                        if (written > maxBytes) {
                            dest.delete()
                            throw IllegalStateException("الملف كبير")
                        }
                        out.write(buf, 0, n)
                        onProgress?.invoke(written, total)
                    }
                }
            }
            return written
        } catch (e: Exception) {
            dest.delete()
            throw e
        } finally {
            c.disconnect()
        }
    }
}
