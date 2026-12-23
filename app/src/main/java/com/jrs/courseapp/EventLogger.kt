package com.jrs.courseapp

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object EventLogger {
    @Synchronized
    fun log(context: Context, event: String, detail: String, error: Throwable? = null) {
        runCatching {
            val dir = File(context.filesDir, "event").apply { mkdirs() }
            val file = File(dir, "events.log")
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val safe = detail.replace(Regex("[\\r\\n]+"), " ").take(1200)
            val line = "$stamp | $event | $safe" +
                (error?.let { " | ${it.javaClass.simpleName}: ${it.message.orEmpty().take(500)}" } ?: "")
            file.appendText(line + "\n", Charsets.UTF_8)
        }
    }
}
