package com.skyphone.overlay

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object OverlayLog {
    private const val TAG = "SkyOverlay"
    private const val MAX_LINES = 120
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lines = ArrayDeque<String>()
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    @Volatile
    var lastRedactedSecret: String? = null

    fun sanitize(msg: String): String {
        var out = msg
        lastRedactedSecret?.takeIf { it.length >= 16 }?.let { secret ->
            if (out.contains(secret)) out = out.replace(secret, "[REDACTED]")
        }
        out = out.replace(Regex("Bearer\\s+[A-Za-z0-9._~+/=-]+"), "Bearer [REDACTED]")
        out = out.replace(Regex("eyJ[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]+"), "[REDACTED_JWT]")
        return out
    }

    fun i(msg: String) {
        emit("I", msg)
        Log.i(TAG, sanitize(msg))
    }

    fun w(msg: String) {
        emit("W", msg)
        Log.w(TAG, sanitize(msg))
    }

    fun e(msg: String, t: Throwable? = null) {
        emit("E", msg)
        Log.e(TAG, sanitize(msg) + (t?.let { " (${it.javaClass.simpleName})" } ?: ""))
    }

    private fun emit(level: String, msg: String) {
        val safe = sanitize(msg)
        val line = synchronized(lines) {
            val entry = "${fmt.format(Date())} $level $safe"
            lines.addLast(entry)
            while (lines.size > MAX_LINES) lines.removeFirst()
            entry
        }
        for (l in listeners) l(line)
    }

    fun addListener(l: (String) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (String) -> Unit) {
        listeners.remove(l)
    }

    fun snapshot(): List<String> = synchronized(lines) { lines.toList() }
}
