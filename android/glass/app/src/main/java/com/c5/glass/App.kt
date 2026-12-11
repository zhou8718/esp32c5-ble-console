package com.c5.glass

import android.app.Application
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val prefs = getSharedPreferences("c5glass", MODE_PRIVATE)
                prefs.edit().putString("crash", sw.toString()).apply()
                File(getExternalFilesDir(null), "crash.txt").writeText(sw.toString())
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }
}
