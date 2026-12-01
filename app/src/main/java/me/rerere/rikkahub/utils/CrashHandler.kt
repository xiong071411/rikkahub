package me.rerere.rikkahub.utils

import android.content.Context
import android.util.Log
import androidx.core.content.edit

private const val TAG = "CrashHandler"
private const val PREFS_NAME = "crash_handler"
private const val KEY_CRASHED = "crashed"
private const val KEY_STACKTRACE = "stacktrace"
private const val MAX_STACKTRACE_LENGTH = 8000

object CrashHandler {
    fun install(context: Context) {
        val appContext = context.applicationContext
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                Log.e(TAG, "Uncaught exception on thread ${thread.name}", throwable)
                markCrashed(appContext, thread, throwable)
            } finally {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    fun hasCrashed(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CRASHED, false)
    }

    fun getStackTrace(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_STACKTRACE, null)
    }

    fun clearCrashed(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { remove(KEY_CRASHED).remove(KEY_STACKTRACE) }
    }

    internal fun formatStackTrace(throwable: Throwable): String = buildString {
        var cause: Throwable? = throwable
        repeat(4) { depth ->
            val error = cause ?: return@buildString
            if (depth > 0) append("Caused by: ")
            append(error.javaClass.name)
            error.message?.let { message ->
                append(": ").append(message, 0, minOf(message.length, 512))
            }
            appendLine()
            val frames = error.stackTrace
            for (index in 0 until minOf(frames.size, 20)) {
                if (length >= MAX_STACKTRACE_LENGTH) return@buildString
                append("\tat ")
                appendLine(frames[index])
            }
            cause = error.cause
        }
    }.take(MAX_STACKTRACE_LENGTH)

    private fun markCrashed(context: Context, thread: Thread, throwable: Throwable) {
        val stackTrace = buildString {
            appendLine("Thread: ${thread.name}")
            append(formatStackTrace(throwable))
        }.take(MAX_STACKTRACE_LENGTH)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit(commit = true) {
                putBoolean(KEY_CRASHED, true)
                putString(KEY_STACKTRACE, stackTrace)
            } // commit() 同步写入，确保崩溃前写完
    }
}
