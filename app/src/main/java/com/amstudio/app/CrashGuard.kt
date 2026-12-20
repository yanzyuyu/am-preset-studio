package com.amstudio.app

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

object CrashGuard {
    private const val FILE_NAME = "last_crash.txt"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                PrintWriter(sw).use { pw ->
                    pw.println("Thread: ${thread.name}")
                    throwable.printStackTrace(pw)
                }
                File(appContext.filesDir, FILE_NAME).writeText(sw.toString().take(8000), Charsets.UTF_8)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun consumeLastCrash(context: Context): String? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        return runCatching {
            val text = file.readText(Charsets.UTF_8).trim()
            file.delete()
            text.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
