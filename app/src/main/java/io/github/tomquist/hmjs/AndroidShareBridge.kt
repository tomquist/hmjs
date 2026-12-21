package io.github.tomquist.hmjs

import android.app.Activity
import android.content.Intent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import androidx.core.content.FileProvider
import java.io.File

class AndroidShareBridge(private val activity: Activity) {
    @JavascriptInterface
    fun setKeepScreenOn(enabled: Boolean) {
        activity.runOnUiThread {
            if (enabled) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    @JavascriptInterface
    fun shareDebugLog() {
        share(
            "hmjs-debug-${System.currentTimeMillis()}.txt",
            DiagnosticLog.read(activity),
        )
    }

    @JavascriptInterface
    fun log(message: String) {
        DiagnosticLog.record(activity, message)
    }

    @JavascriptInterface
    fun share(requestedName: String, json: String) {
        try {
            val directory = File(activity.cacheDir, "diagnostics").apply { mkdirs() }
            val safeName = requestedName
                .replace(Regex("[^a-zA-Z0-9_.-]"), "-")
                .ifBlank { "hmjs-diagnostics.json" }
            val file = File(directory, safeName)
            file.writeText(json)

            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                file,
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = if (safeName.endsWith(".txt")) "text/plain" else "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "B2500 Evidence battery diagnostic log")
                putExtra(Intent.EXTRA_TEXT, safeName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.runOnUiThread {
                activity.startActivity(Intent.createChooser(sendIntent, "Send diagnostic log"))
                complete("")
            }
        } catch (error: Exception) {
            complete(error.message ?: "Could not share the diagnostic log")
        }
    }

    private fun complete(error: String) {
        val escaped = org.json.JSONObject.quote(error)
        activity.runOnUiThread {
            (activity as? MainActivity)?.evaluateJavascript(
                "window.__hmAndroidShareResult && window.__hmAndroidShareResult($escaped);",
            )
        }
    }
}
