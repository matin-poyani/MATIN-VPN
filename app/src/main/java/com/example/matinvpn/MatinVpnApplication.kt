package com.example.matinvpn

import Models.CrashReportStore
import Models.AppUpdateWorker
import Models.TelemetryReportRepository
import Models.TelemetryReportWorker
import android.app.Application
import android.util.Log
import kotlin.system.exitProcess

/** Installs process-wide crash capture and schedules privacy-minimal background reports. */
class MatinVpnApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            AppUpdateWorker.schedule(this)
        } catch (error: Exception) {
            Log.e("APP_UPDATE", "Could not schedule background update checks", error)
        }
        try {
            TelemetryReportRepository.recordInstallIfNeeded(this)
            TelemetryReportWorker.schedule(
                this,
                TelemetryReportRepository.isEnabled(this)
            )
        } catch (error: Exception) {
            Log.e("APP_TELEMETRY", "Could not initialize anonymous reporting", error)
        }
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                CrashReportStore.save(this, thread, error)
            } catch (writeError: Exception) {
                Log.e("VPN_CRASH", "Could not save crash report", writeError)
            } catch (writeError: OutOfMemoryError) {
                System.err.println("Could not save crash report after an out-of-memory error")
            }
            try {
                TelemetryReportRepository.recordError(this, error)
            } catch (reportError: Exception) {
                Log.e("APP_TELEMETRY", "Could not queue crash summary", reportError)
            } catch (reportError: OutOfMemoryError) {
                System.err.println("Could not queue crash summary after an out-of-memory error")
            }
            if (previousHandler != null) {
                previousHandler.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                exitProcess(10)
            }
        }
    }
}
