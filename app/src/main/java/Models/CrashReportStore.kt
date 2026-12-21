package Models

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter

/** Keeps one local crash trace so the user can inspect or share it after restarting the app. */
object CrashReportStore {
    private const val REPORT_FILE = "last_crash_report.txt"

    fun save(context: Context, thread: Thread, error: Throwable) {
        if (error is OutOfMemoryError) {
            FileOutputStream(File(context.filesDir, REPORT_FILE)).use { output ->
                output.write(
                    "MATIN VPN crash report\nType: OutOfMemoryError\nThread: ${thread.name}\n"
                        .toByteArray(Charsets.UTF_8)
                )
            }
            return
        }
        val stackTrace = StringWriter().also { writer ->
            error.printStackTrace(PrintWriter(writer))
        }.toString()
        val report = buildString {
            appendLine("MATIN VPN crash report")
            appendLine("Time: ${System.currentTimeMillis()}")
            appendLine("Thread: ${thread.name}")
            appendLine()
            append(stackTrace)
        }
        File(context.filesDir, REPORT_FILE).writeText(report)
    }

    fun read(context: Context): String? {
        val file = File(context.filesDir, REPORT_FILE)
        if (!file.exists()) return null
        return try {
            file.readText()
        } catch (error: IOException) {
            Log.e("VPN_CRASH", "Could not read saved crash report", error)
            null
        }
    }

    fun clear(context: Context) {
        val file = File(context.filesDir, REPORT_FILE)
        if (file.exists() && !file.delete()) {
            Log.e("VPN_CRASH", "Could not delete saved crash report")
        }
    }
}
