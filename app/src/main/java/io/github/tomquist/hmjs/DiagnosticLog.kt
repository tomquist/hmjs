package io.github.tomquist.hmjs

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticLog {
    private const val MAX_BYTES = 512 * 1024
    private val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun record(context: Context, message: String) {
        try {
            val file = file(context)
            file.parentFile?.mkdirs()
            file.appendText("${formatter.format(Date())} $message\n")
            if (file.length() > MAX_BYTES) {
                file.writeText(file.readText().takeLast(MAX_BYTES / 2))
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun read(context: Context): String {
        val entries = try {
            file(context).readText()
        } catch (_: Exception) {
            ""
        }
        return buildString {
            appendLine("B2500 Evidence Android diagnostic log")
            appendLine("Exported: ${formatter.format(Date())}")
            appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine()
            append(entries.ifBlank { "No B2500 Evidence diagnostic events were recorded.\n" })
        }
    }

    private fun file(context: Context) = File(context.cacheDir, "diagnostics/hmjs-debug.log")

    fun record(message: String) {
        currentContext?.let { record(it, message) }
    }

    @Volatile
    var currentContext: Context? = null
}
