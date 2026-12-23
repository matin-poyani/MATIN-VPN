package Models

import android.content.Context
import android.util.Log
import java.io.File

/** Removes crash traces saved by older builds; crash details are no longer stored on-device. */
object CrashReportStore {
    private const val REPORT_FILE = "last_crash_report.txt"

    fun clear(context: Context) {
        val file = File(context.filesDir, REPORT_FILE)
        if (file.exists() && !file.delete()) {
            Log.e("VPN_CRASH", "Could not delete saved crash report")
        }
    }
}
