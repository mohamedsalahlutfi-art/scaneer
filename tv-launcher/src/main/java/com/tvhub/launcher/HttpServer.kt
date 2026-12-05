package com.tvhub.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Tiny HTTP server (port 8765) that serves the phone remote (assets/web) and a JSON API.
 * Everything except /api/ping, /api/pair and the static files needs the pairing token.
 */
class HttpServer(
    private val ctx: Context,
    private val store: Store,
    private val repo: PrayerRepo,
    private val port: Int = 8765
) {
    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(8)
    private val failures = ConcurrentHashMap<String, Pair<Int, Long>>()

    @Volatile var installStatus = "idle"

    fun start() {
        thread(name = "tvhub-http", isDaemon = true) {
            try {
                val ss = ServerSocket(port)
                server = ss
                while (!ss.isClosed) {
                    val s = ss.accept()
                    pool.execute { handle(s) }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        try { server?.close() } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ plumbing

    private class Req(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val input: InputStream,
        val length: Long
    ) {
        fun json(): JSONObject {
            if (length <= 0) return JSONObject()
            if (length > 1_000_000) throw IllegalArgumentException("body too large")
            val b = ByteArray(length.toInt())
            var off = 0
            while (off < b.size) {
                val n = input.read(b, off, b.size - off)
                if (n < 0) break
                off += n
            }
            return JSONObject(String(b, 0, off, Charsets.UTF_8))
        }
    }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 60_000
            val inp = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()
            val head = readHead(inp) ?: return
            val lines = head.split("\r\n")
            val parts = lines[0].split(" ")
            if (parts.size < 2) return
            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val c = lines[i].indexOf(':')
                if (c > 0) headers[lines[i].substring(0, c).trim().lowercase()] = lines[i].substring(c + 1).trim()
            }
            val rawPath = parts[1]
            val q = rawPath.indexOf('?')
            val path = if (q >= 0) rawPath.substring(0, q) else rawPath
            val query = HashMap<String, String>()
            if (q >= 0) rawPath.substring(q + 1).split("&").forEach {
                if (it.isNotEmpty()) {
                    val kv = it.split("=", limit = 2)
                    query[URLDecoder.decode(kv[0], "UTF-8")] =
                        if (kv.size > 1) URLDecoder.decode(kv[1], "UTF-8") else ""
                }
            }
            val len = headers["content-length"]?.toLongOrNull() ?: 0L
            val req = Req(parts[0].uppercase(), path, query, headers, inp, len)
            val ip = s.inetAddress?.hostAddress ?: "?"
            try {
                route(req, out, ip)
            } catch (e: IllegalArgumentException) {
                json(out, 400, JSONObject().put("error", e.message ?: "bad request"))
            } catch (e: Exception) {
                json(out, 500, JSONObject().put("error", e.message ?: e.javaClass.simpleName))
            }
            out.flush()
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    private fun readHead(inp: InputStream): String? {
        val sb = ByteArrayOutputStream()
        var matched = 0
        val end = byteArrayOf(13, 10, 13, 10)
        while (sb.size() < 16 * 1024) {
            val b = inp.read()
            if (b < 0) return null
            sb.write(b)
            matched = if (b.toByte() == end[matched]) matched + 1 else if (b.toByte() == end[0]) 1 else 0
            if (matched == 4) return String(sb.toByteArray(), 0, sb.size() - 4, Charsets.UTF_8)
        }
        return null
    }

    private fun send(out: OutputStream, status: Int, type: String, body: ByteArray, extra: String = "") {
        val reason = when (status) {
            200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"
            429 -> "Too Many Requests"; else -> "Error"
        }
        val h = "HTTP/1.1 $status $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n$extra\r\n"
        out.write(h.toByteArray())
        out.write(body)
    }

    private fun json(out: OutputStream, status: Int, o: Any) =
        send(out, status, "application/json; charset=utf-8", o.toString().toByteArray(Charsets.UTF_8))

    private fun ok(out: OutputStream, extra: JSONObject = JSONObject()) =
        json(out, 200, extra.put("ok", true))

    private fun mime(p: String) = when (p.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "application/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "png" -> "image/png"
        "svg" -> "image/svg+xml"
        "webmanifest", "json" -> "application/manifest+json"
        else -> "application/octet-stream"
    }

    private fun static(out: OutputStream, path: String) {
        val p = (if (path == "/" || path.isEmpty()) "index.html" else path.trimStart('/'))
        if (p.contains("..")) return json(out, 404, JSONObject().put("error", "not found"))
        try {
            val b = ctx.assets.open("web/$p").use { it.readBytes() }
            send(out, 200, mime(p), b)
        } catch (_: Exception) {
            json(out, 404, JSONObject().put("error", "not found"))
        }
    }

    // ------------------------------------------------------------------ routing

    private fun route(r: Req, out: OutputStream, ip: String) {
        if (!r.path.startsWith("/api/")) return static(out, r.path)

        when (r.path) {
            "/api/ping" -> return json(out, 200, JSONObject()
                .put("app", "tvhub").put("name", "TV Hub").put("version", BuildConfigCompat.VERSION))
            "/api/pair" -> return pair(r, out, ip)
        }

        val token = r.headers["x-token"] ?: r.query["t"]
        if (!store.hasToken(token)) return json(out, 401, JSONObject().put("error", "unauthorized"))

        when (r.path) {
            "/api/state" -> state(out)
            "/api/apps" -> apps(out)
            "/api/icon" -> icon(r, out)
            "/api/launch" -> launch(r, out)
            "/api/key" -> key(r, out)
            "/api/text" -> {
                val done = Adb.text(r.json().getString("text").take(200))
                if (done) ok(out) else json(out, 500, JSONObject().put("error", adbErr()))
            }
            "/api/volume" -> { Sound.setVolume(ctx, r.json().optInt("delta", 1)); ok(out) }
            "/api/prayer" -> prayer(out)
            "/api/prayer/settings" -> prayerSettings(r, out)
            "/api/prayer/refresh" -> {
                thread { repo.today(); repo.tomorrow() }
                ok(out)
            }
            "/api/adhan/list" -> json(out, 200, JSONObject().put("files", adhanFiles()))
            "/api/adhan/upload" -> adhanUpload(r, out)
            "/api/adhan/url" -> adhanUrl(r, out)
            "/api/adhan/search" -> adhanSearch(r, out)
            "/api/adhan/archive" -> adhanArchive(r, out)
            "/api/adhan/test" -> {
                val f = r.json().optString("file", "").ifEmpty { null }
                Sound.playAdhan(ctx, f, "تجربة الأذان"); ok(out)
            }
            "/api/adhan/stop" -> { Sound.stopAdhan(); ok(out) }
            "/api/adhan/delete" -> adhanDelete(r, out)
            "/api/radio" -> json(out, 200, JSONObject().put("stations", store.stations())
                .put("playing", Sound.radioPlaying).put("name", Sound.radioName).put("error", Sound.radioError))
            "/api/radio/play" -> {
                val b = r.json()
                Sound.playRadio(ctx, b.optString("name", "راديو"), b.getString("url")); ok(out)
            }
            "/api/radio/stop" -> { Sound.stopRadio(); ok(out) }
            "/api/radio/add" -> {
                val b = r.json()
                val url = b.getString("url")
                if (!url.startsWith("http")) throw IllegalArgumentException("الرابط لازم يبدأ بـ http")
                store.addStation(b.optString("name", "محطة").take(60), url); ok(out)
            }
            "/api/radio/remove" -> { store.removeStation(r.json().getInt("index")); ok(out) }
            "/api/open" -> openUrl(r, out)
            "/api/install" -> install(r, out)
            "/api/install/status" -> json(out, 200, JSONObject().put("status", installStatus))
            "/api/update/check" -> updateCheck(out)
            "/api/pair/new" -> {
                // regenerate the PIN and drop all paired phones
                store.revokeAll(); store.newPin(); ok(out)
            }
            else -> json(out, 404, JSONObject().put("error", "unknown endpoint"))
        }
    }

    private fun adbErr() = "الاتصال بـ ADB غير جاهز: ${Adb.lastError ?: "فعّل MiTV Adb debugging واسمح للجهاز على الشاشة"}"

    // ------------------------------------------------------------------ pairing

    private fun pair(r: Req, out: OutputStream, ip: String) {
        val (n, until) = failures[ip] ?: (0 to 0L)
        if (System.currentTimeMillis() < until)
            return json(out, 429, JSONObject().put("error", "محاولات كثيرة، انتظر دقيقة"))
        val pin = r.json().optString("pin")
        if (pin.isNotEmpty() && pin == store.pin) {
            failures.remove(ip)
            val b = ByteArray(24); SecureRandom().nextBytes(b)
            val token = b.joinToString("") { "%02x".format(it) }
            store.addToken(token)
            json(out, 200, JSONObject().put("ok", true).put("token", token))
        } else {
            val c = n + 1
            failures[ip] = c to (if (c >= 5) System.currentTimeMillis() + 60_000 else 0L)
            json(out, 401, JSONObject().put("error", "رمز الاقتران غير صحيح"))
        }
    }

    // ------------------------------------------------------------------ state / apps / keys

    private fun state(out: OutputStream) {
        val now = System.currentTimeMillis()
        val nx = repo.next(now)
        val o = JSONObject()
            .put("now", now)
            .put("adhan", JSONObject().put("playing", Sound.adhanPlaying).put("label", Sound.adhanLabel))
            .put("radio", JSONObject().put("playing", Sound.radioPlaying).put("name", Sound.radioName))
            .put("install", installStatus)
        if (nx != null) o.put("next", JSONObject().put("key", nx.key).put("name", Prayers.names[nx.key])
            .put("at", nx.atMillis).put("in", (nx.atMillis - now) / 1000))
        json(out, 200, o)
    }

    private fun launchables(): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val set = LinkedHashMap<String, String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val i = Intent(Intent.ACTION_MAIN).addCategory(cat)
            pm.queryIntentActivities(i, 0).forEach {
                val pkg = it.activityInfo.packageName
                if (pkg != ctx.packageName && !set.containsKey(pkg)) set[pkg] = it.loadLabel(pm).toString()
            }
        }
        return set.entries.map { it.key to it.value }.sortedBy { it.second.lowercase() }
    }

    private fun apps(out: OutputStream) {
        val a = JSONArray()
        launchables().forEach { (p, n) -> a.put(JSONObject().put("pkg", p).put("name", n)) }
        json(out, 200, JSONObject().put("apps", a))
    }

    private fun icon(r: Req, out: OutputStream) {
        val pkg = r.query["pkg"] ?: throw IllegalArgumentException("pkg")
        val d = try { ctx.packageManager.getApplicationIcon(pkg) } catch (_: Exception) {
            return json(out, 404, JSONObject().put("error", "no icon"))
        }
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 96, 96)
        d.draw(Canvas(bmp))
        val bo = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bo)
        send(out, 200, "image/png", bo.toByteArray(), "Cache-Control: max-age=3600\r\n")
    }

    private fun launch(r: Req, out: OutputStream) {
        val pkg = r.json().getString("pkg")
        if (!pkg.matches(Regex("[A-Za-z0-9_.]+"))) throw IllegalArgumentException("اسم الحزمة غير صالح")
        launchPackage(pkg)
        ok(out)
    }

    /** Launch via adb (works from the background); falls back to a plain startActivity. */
    fun launchPackage(pkg: String) {
        val pm = ctx.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
            ?: throw IllegalArgumentException("التطبيق غير مثبت")
        val comp = intent.component
        if (comp != null && comp.className.matches(Regex("[A-Za-z0-9_.$]+")) &&
            Adb.shell("am start -n '${comp.packageName}/${comp.className}'") != null) return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }

    private fun key(r: Req, out: OutputStream) {
        val k = r.json().getString("key")
        if (!Adb.keycodes.containsKey(k)) throw IllegalArgumentException("مفتاح غير معروف")
        if (Adb.key(k)) return ok(out)
        // adb unavailable: volume still works natively
        when (k) {
            "vol_up" -> { Sound.setVolume(ctx, 1); return ok(out) }
            "vol_down" -> { Sound.setVolume(ctx, -1); return ok(out) }
        }
        json(out, 500, JSONObject().put("error", adbErr()))
    }

    // ------------------------------------------------------------------ prayer + adhan

    private fun prayer(out: OutputStream) {
        val now = System.currentTimeMillis()
        val t = repo.today()
        val times = JSONObject()
        val settings = JSONObject()
        Prayers.keys.forEach { k ->
            if (t != null) times.put(k, repo.fmt(t[k]!!))
            settings.put(k, JSONObject().put("name", Prayers.names[k])
                .put("enabled", store.adhanEnabled(k)).put("file", store.adhanFile(k) ?: JSONObject.NULL)
                .put("offset", store.offset(k)))
        }
        json(out, 200, JSONObject().put("city", store.city).put("now", now)
            .put("hasTimes", t != null).put("times", times).put("settings", settings)
            .put("files", adhanFiles()).put("lat", store.lat).put("lng", store.lng).put("method", store.method))
    }

    private fun prayerSettings(r: Req, out: OutputStream) {
        val b = r.json()
        val k = b.getString("key")
        if (k !in Prayers.keys && k != "all") throw IllegalArgumentException("صلاة غير معروفة")
        val targets = if (k == "all") Prayers.adhanKeys else listOf(k)
        targets.forEach { p ->
            if (b.has("enabled")) store.setAdhanEnabled(p, b.getBoolean("enabled"))
            if (b.has("file")) store.setAdhanFile(p, if (b.isNull("file")) null else safeName(b.getString("file")))
            if (b.has("offset")) store.setOffset(p, b.getInt("offset"))
        }
        if (b.has("method")) store.method = b.getInt("method")
        thread { repo.today(); repo.tomorrow() }
        ok(out)
    }

    private fun adhanFiles(): JSONArray {
        val a = JSONArray()
        (Sound.adhanDir(ctx).listFiles() ?: emptyArray()).sortedBy { it.name.lowercase() }.forEach {
            a.put(JSONObject().put("name", it.name).put("size", it.length()))
        }
        return a
    }

    private val audioExt = setOf("mp3", "m4a", "ogg", "wav", "aac", "opus")

    private fun safeName(n: String): String {
        val base = n.substringAfterLast('/').replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").trim().take(80)
        val ext = base.substringAfterLast('.', "").lowercase()
        if (ext !in audioExt) throw IllegalArgumentException("الصيغ المدعومة: ${audioExt.joinToString()}")
        if (base.startsWith(".")) throw IllegalArgumentException("اسم غير صالح")
        return base
    }

    private fun adhanUpload(r: Req, out: OutputStream) {
        val name = safeName(r.query["name"] ?: throw IllegalArgumentException("name"))
        val max = 40L * 1024 * 1024
        if (r.length <= 0 || r.length > max) throw IllegalArgumentException("حجم الملف لازم يكون أقل من 40 ميجا")
        val dest = File(Sound.adhanDir(ctx), name)
        var left = r.length
        FileOutputStream(dest).use { f ->
            val buf = ByteArray(64 * 1024)
            while (left > 0) {
                val n = r.input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                f.write(buf, 0, n); left -= n
            }
        }
        if (left > 0) { dest.delete(); throw IllegalArgumentException("انقطع الرفع") }
        ok(out, JSONObject().put("name", name))
    }

    private fun adhanUrl(r: Req, out: OutputStream) {
        val b = r.json()
        val url = b.getString("url")
        if (!url.startsWith("http")) throw IllegalArgumentException("الرابط لازم يبدأ بـ http")
        val guess = url.substringBefore('?').substringAfterLast('/').ifEmpty { "adhan.mp3" }
        val name = safeName(b.optString("name", "").ifEmpty { URLDecoder.decode(guess, "UTF-8") })
        Net.download(url, File(Sound.adhanDir(ctx), name), 40L * 1024 * 1024)
        ok(out, JSONObject().put("name", name))
    }

    private fun adhanSearch(r: Req, out: OutputStream) {
        val q = (r.query["q"] ?: "adhan").take(80)
        val url = "https://archive.org/advancedsearch.php?q=" +
                URLEncoder.encode("($q) AND mediatype:audio", "UTF-8") +
                "&fl%5B%5D=identifier&fl%5B%5D=title&rows=20&output=json"
        val docs = JSONObject(Net.getString(url)).getJSONObject("response").getJSONArray("docs")
        val a = JSONArray()
        for (i in 0 until docs.length()) {
            val d = docs.getJSONObject(i)
            a.put(JSONObject().put("id", d.getString("identifier")).put("title", d.optString("title", d.getString("identifier"))))
        }
        json(out, 200, JSONObject().put("results", a).put("source", "archive.org"))
    }

    /** Pick a reasonably small mp3 from an archive.org item and download it. */
    private fun adhanArchive(r: Req, out: OutputStream) {
        val id = r.json().getString("id")
        if (!id.matches(Regex("[A-Za-z0-9._-]+"))) throw IllegalArgumentException("معرّف غير صالح")
        val meta = JSONObject(Net.getString("https://archive.org/metadata/$id"))
        val files = meta.optJSONArray("files") ?: throw IllegalArgumentException("لا ملفات")
        var best: JSONObject? = null
        for (i in 0 until files.length()) {
            val f = files.getJSONObject(i)
            val n = f.optString("name")
            val size = f.optString("size", "0").toLongOrNull() ?: 0L
            if (n.lowercase().endsWith(".mp3") && size in 1..(15L * 1024 * 1024)) {
                if (best == null || size > (best.optString("size", "0").toLongOrNull() ?: 0L)) best = f
            }
        }
        val pick = best ?: throw IllegalArgumentException("ما لقيت ملف mp3 مناسب في هذا العنصر")
        val fname = safeName(id + ".mp3")
        val enc = URLEncoder.encode(pick.getString("name"), "UTF-8").replace("+", "%20")
        Net.download("https://archive.org/download/$id/$enc", File(Sound.adhanDir(ctx), fname), 40L * 1024 * 1024)
        ok(out, JSONObject().put("name", fname))
    }

    private fun adhanDelete(r: Req, out: OutputStream) {
        val name = safeName(r.json().getString("file"))
        File(Sound.adhanDir(ctx), name).delete()
        Prayers.keys.forEach { if (store.adhanFile(it) == name) store.setAdhanFile(it, null) }
        ok(out)
    }

    // ------------------------------------------------------------------ open url / install / update

    /** Opens a web page or Play Store page on the TV (via adb so it works from the background). */
    private fun openUrl(r: Req, out: OutputStream) {
        val url = r.json().getString("url").trim()
        if (!(url.startsWith("https://") || url.startsWith("http://") || url.startsWith("market://")))
            throw IllegalArgumentException("الرابط لازم يبدأ بـ https أو market")
        if (url.any { it.isWhitespace() || it == '\'' || it == '"' || it == '`' || it == '$' || it == ';' || it == '&' && !url.startsWith("http") })
            throw IllegalArgumentException("الرابط فيه رموز غير مسموحة")
        val quoted = "'" + url.replace("'", "") + "'"
        if (Adb.shell("am start -a android.intent.action.VIEW -d $quoted") == null)
            throw IllegalArgumentException(adbErr())
        ok(out)
    }

    private fun install(r: Req, out: OutputStream) {
        val url = r.json().getString("url")
        if (!url.startsWith("http")) throw IllegalArgumentException("الرابط لازم يبدأ بـ http")
        if (installStatus.startsWith("downloading") || installStatus.startsWith("installing"))
            throw IllegalArgumentException("فيه تثبيت شغّال الحين")
        thread(name = "tvhub-install") { downloadAndInstall(url) }
        ok(out)
    }

    fun downloadAndInstall(url: String) {
        try {
            installStatus = "downloading"
            val f = File(ctx.cacheDir, "apks/app.apk")
            Net.download(url, f, 400L * 1024 * 1024) { w, t ->
                installStatus = "downloading ${w / 1_000_000}" + (if (t > 0) "/${t / 1_000_000}" else "") + " MB"
            }
            installStatus = "installing"
            if (Adb.install(f)) {
                installStatus = "done"
            } else {
                // fall back to the system installer
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
                installStatus = "opened-installer"
            }
        } catch (e: Exception) {
            installStatus = "error: ${e.message}"
        }
    }

    private fun updateCheck(out: OutputStream) {
        val repoName = store.updateRepo
        val all = JSONArray(Net.getString("https://api.github.com/repos/$repoName/releases?per_page=30"))
        var o: JSONObject? = null
        for (i in 0 until all.length()) {
            val r = all.getJSONObject(i)
            if (r.optString("tag_name").startsWith("tvhub-") && !r.optBoolean("draft")) { o = r; break }
        }
        if (o == null) { json(out, 200, JSONObject().put("ok", true).put("tag", "").put("current", BuildConfigCompat.VERSION).put("assets", JSONArray())); return }
        val tag = o.optString("tag_name")
        val assets = o.optJSONArray("assets") ?: JSONArray()
        val res = JSONObject().put("tag", tag).put("current", BuildConfigCompat.VERSION)
        val list = JSONArray()
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            list.put(JSONObject().put("name", a.getString("name")).put("url", a.getString("browser_download_url")))
        }
        json(out, 200, res.put("assets", list).put("ok", true))
    }
}

object BuildConfigCompat {
    const val VERSION = "1.0.0"
}
