package com.tvhub.remote

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phone remote: finds the TV on the Wi-Fi, shows the remote page the TV serves, and (Android only)
 * can run commands in Termux after you approve each one.
 */
class MainActivity : Activity() {
    companion object {
        private var current = WeakReference<MainActivity>(null)
        private const val PORT = 8765
        private const val REQ_FILE = 11
        private const val REQ_TERMUX_PERM = 12
        private const val TERMUX_PERM = "com.termux.permission.RUN_COMMAND"

        fun deliverTermux(id: String, json: String) {
            val a = current.get() ?: return
            a.runOnUiThread {
                a.web?.evaluateJavascript(
                    "window.onTermuxResult && window.onTermuxResult(${JSONObject.quote(id)}, ${JSONObject.quote(json)})", null
                )
            }
        }
    }

    private val gold = Color.parseColor("#E8C468")
    private val ui = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var pendingTermux: Pair<String, String>? = null
    private val prefs by lazy { getSharedPreferences("remote", MODE_PRIVATE) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        val host = prefs.getString("host", null)
        if (host == null) showConnect() else showWeb(host)
    }

    override fun onDestroy() {
        if (current.get() === this) current = WeakReference(null)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    // ------------------------------------------------------------------ connect screen

    private fun showConnect() {
        web = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#0C1030")); setPadding(dp(28), dp(64), dp(28), dp(28))
        }
        fun t(s: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            text = s; textSize = size; setTextColor(color); gravity = Gravity.CENTER
        }
        root.addView(t("TV Hub", 30f, gold))
        root.addView(t("اربط الموبايل بشاشتك", 16f))
        val status = t("", 14f, Color.parseColor("#AAFFFFFF")).apply { setPadding(0, dp(16), 0, dp(8)) }
        val ip = EditText(this).apply {
            hint = "عنوان الشاشة مثل 192.168.1.222"; setHintTextColor(Color.GRAY); setTextColor(Color.WHITE)
            inputType = android.text.InputType.TYPE_CLASS_PHONE; textDirection = View.TEXT_DIRECTION_LTR
        }
        val scan = Button(this).apply { text = "بحث تلقائي في الشبكة" }
        val go = Button(this).apply { text = "اتصال" }
        root.addView(status); root.addView(scan); root.addView(ip); root.addView(go)
        scan.setOnClickListener { scanNetwork(status, ip, scan) }
        go.setOnClickListener {
            val h = ip.text.toString().trim()
            if (h.isEmpty()) return@setOnClickListener
            prefs.edit().putString("host", h).apply(); showWeb(h)
        }
        setContentView(root)
        scanNetwork(status, ip, scan)
    }

    private fun phoneIp(): String? {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) for (a in ni.inetAddresses)
                if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) return a.hostAddress
        } catch (_: Exception) {}
        return null
    }

    private fun scanNetwork(status: TextView, ip: EditText, scan: Button) {
        val mine = phoneIp()
        if (mine == null) { status.text = "الموبايل مو متصل بالواي فاي"; return }
        val base = mine.substringBeforeLast('.')
        status.text = "جاري البحث عن الشاشة في $base.x …"
        scan.isEnabled = false
        val pool = Executors.newFixedThreadPool(48)
        val left = AtomicInteger(254)
        var found: String? = null
        for (i in 1..254) pool.execute {
            val host = "$base.$i"
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, PORT), 450)
                    s.soTimeout = 800
                    s.getOutputStream().write("GET /api/ping HTTP/1.0\r\nHost: $host\r\n\r\n".toByteArray())
                    val body = s.getInputStream().readBytes().toString(Charsets.UTF_8)
                    if (body.contains("\"tvhub\"")) synchronized(this) { if (found == null) found = host }
                }
            } catch (_: Exception) {
            }
            if (left.decrementAndGet() == 0) ui.post {
                scan.isEnabled = true
                val f = found
                if (f != null) {
                    status.text = "لقيت الشاشة: $f"; ip.setText(f)
                    prefs.edit().putString("host", f).apply(); showWeb(f)
                } else status.text = "ما لقيت الشاشة. تأكد إن TV Hub شغّال عليها، أو اكتب العنوان يدويًا."
                pool.shutdown()
            }
        }
    }

    // ------------------------------------------------------------------ web view

    private fun showWeb(host: String) {
        val w = WebView(this)
        web = w
        w.setBackgroundColor(Color.parseColor("#0C1030"))
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            mediaPlaybackRequiresUserGesture = false
        }
        w.addJavascriptInterface(Bridge(host), "Android")
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.host == host) return false
                startActivity(Intent(Intent.ACTION_VIEW, r.url)); return true
            }

            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: android.webkit.WebResourceError) {
                if (r.isForMainFrame) {
                    v.loadData(
                        "<html dir='rtl' style='background:#0c1030;color:#fff;font-family:sans-serif;text-align:center;padding:40px'>" +
                                "<h2>الشاشة ما ردّت</h2><p>تأكد إن الشاشة شغّالة وTV Hub مفتوح عليها، وإن الموبايل على نفس الواي فاي.</p>" +
                                "<p><a style='color:#e8c468' href='http://$host:$PORT/'>إعادة المحاولة</a></p></html>",
                        "text/html; charset=utf-8", null
                    )
                }
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            // lets the page's file input (adhan upload) open the system picker
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null); fileCb = cb
                val i = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                return try { startActivityForResult(Intent.createChooser(i, "اختر ملف الأذان"), REQ_FILE); true }
                catch (_: Exception) { fileCb = null; false }
            }
        }
        setContentView(w)
        w.loadUrl("http://$host:$PORT/")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILE) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            fileCb?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            fileCb = null
        } else super.onActivityResult(requestCode, resultCode, data)
    }

    // ------------------------------------------------------------------ JS bridge

    private inner class Bridge(private val host: String) {
        @JavascriptInterface fun hasTermux(): Boolean = try {
            packageManager.getPackageInfo("com.termux", 0); true
        } catch (_: PackageManager.NameNotFoundException) { false }

        @JavascriptInterface fun getTvHost(): String = host

        @JavascriptInterface fun changeTv() {
            ui.post { prefs.edit().remove("host").apply(); showConnect() }
        }

        @JavascriptInterface fun copyText(s: String) {
            ui.post {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("cmd", s))
            }
        }

        /** Every command is shown in a native dialog first: the page alone can never run anything. */
        @JavascriptInterface fun termuxRun(id: String, cmd: String) {
            ui.post {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("تشغيل أمر في Termux؟")
                    .setMessage(cmd.take(1500))
                    .setPositiveButton("تشغيل") { _, _ -> runInTermux(id, cmd) }
                    .setNegativeButton("إلغاء") { _, _ -> deliverTermux(id, JSONObject().put("error", "ألغيت التنفيذ").toString()) }
                    .show()
            }
        }
    }

    private fun runInTermux(id: String, cmd: String) {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(TERMUX_PERM) != PackageManager.PERMISSION_GRANTED) {
            pendingTermux = id to cmd
            requestPermissions(arrayOf(TERMUX_PERM), REQ_TERMUX_PERM)
            return
        }
        try {
            val back = Intent(this, TermuxResultReceiver::class.java).putExtra("id", id)
            val pi = PendingIntent.getBroadcast(
                this, id.hashCode(), back, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            val i = Intent("com.termux.RUN_COMMAND").setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", cmd))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
            startForegroundService(i)
        } catch (e: Exception) {
            deliverTermux(id, JSONObject().put("error",
                "تعذّر تشغيل Termux: ${e.message}. فعّل allow-external-apps=true في Termux وامنح الصلاحية.").toString())
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == REQ_TERMUX_PERM) {
            val p = pendingTermux; pendingTermux = null
            if (p != null) {
                if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) runInTermux(p.first, p.second)
                else deliverTermux(p.first, JSONObject().put("error",
                    "لم تُمنح صلاحية Termux. فعّلها من إعدادات التطبيق ← الأذونات.").toString())
            }
        }
    }
}
