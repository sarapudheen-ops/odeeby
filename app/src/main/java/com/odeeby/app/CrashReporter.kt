package com.odeeby.app

import android.app.Application
import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant

/**
 * Debug-only last-crash store.
 *
 * A startup crash on a real phone used to leave a blank screen and no way to
 * see what failed. The handler writes the stack trace to a file before the
 * process dies; the next launch reads it back and shows it on screen, and the
 * self-test export includes it so the owner can share it.
 */
internal object CrashReporter {
    private const val FILE_NAME = "last_crash.txt"
    private const val TAG = "CrashReporter"

    /** Installs the handler. Call once, first thing in [Application.onCreate]. */
    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(app, thread, throwable) }
                .onFailure { Log.e(TAG, "could not store crash report", it) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun write(context: Context, thread: Thread, throwable: Throwable) {
        val trace = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }.toString()
        val text = buildString {
            appendLine("Odeeby crash report")
            appendLine("time: ${Instant.now()}")
            appendLine("thread: ${thread.name}")
            appendLine()
            append(trace)
        }
        File(context.filesDir, FILE_NAME).writeText(text)
        Log.e(TAG, "stored crash report (${trace.length} chars)")
    }

    /** The stored stack trace from the previous run, or null when there is none. */
    fun lastCrash(context: Context): String? =
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (file.isFile) file.readText().ifBlank { null } else null
        }.getOrNull()

    /** Forgets the stored crash after the owner has seen it. */
    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }
}
