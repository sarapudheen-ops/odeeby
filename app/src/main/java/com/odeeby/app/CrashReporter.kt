package com.odeeby.app

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Keeps the last startup crash on disk so the next launch can say what happened.
 *
 * A crash during composition leaves the launch window on screen and nothing
 * else: no dialog, no stack trace, no clue. That is exactly how a broken build
 * reached a phone and looked like "the app opens and shows nothing". The trace
 * is written next to the app's own files, uncaught exceptions are still handed
 * to the platform default, and the report is debug-only in its display (the
 * file is small and local, never uploaded).
 */
object CrashReporter {

    private const val FILE_NAME = "last-crash.txt"
    private const val MAX_BYTES = 64 * 1024

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    /** The previous run's crash, or null when the last launch was clean. */
    fun lastCrash(context: Context): String? = runCatching {
        val file = file(context)
        if (!file.exists()) return null
        file.readText().takeIf { it.isNotBlank() }
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    /**
     * Installs the handler. Call once, from [OdeebyApp.onCreate].
     *
     * Note this intentionally keeps the platform's own handling: an app that
     * swallows its crashes is worse than one that dies loudly, because the
     * store, the logs and the user all lose the one piece of evidence.
     */
    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(context, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun write(context: Context, throwable: Throwable) {
        val trace = StringWriter().also { copy ->
            PrintWriter(copy).use { writer -> throwable.printStackTrace(writer) }
        }.toString()
        val entry = buildString {
            append("Odeeby stopped while starting up.\n\n")
            append(trace.take(MAX_BYTES))
        }
        val file = file(context)
        file.parentFile?.mkdirs()
        file.writeText(entry)
    }
}
