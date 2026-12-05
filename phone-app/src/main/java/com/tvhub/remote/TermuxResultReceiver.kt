package com.tvhub.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/** Receives the output of a command we asked Termux to run and hands it to the web page. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val b = intent.getBundleExtra("result")
        val o = JSONObject()
        if (b == null) {
            o.put("error", "Termux لم يرجع نتيجة")
        } else {
            o.put("stdout", b.getString("stdout", ""))
            o.put("stderr", b.getString("stderr", ""))
            o.put("exitCode", b.getInt("exitCode", -1))
            val err = b.getInt("err", -1)
            if (err > 0) o.put("error", b.getString("errmsg", "خطأ Termux ($err)"))
        }
        MainActivity.deliverTermux(id, o.toString())
    }
}
