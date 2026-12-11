package com.example.core

import android.util.Log
import com.example.BuildConfig

/**
 * Debug-gated logger. Never emits logs in release builds (and ProGuard strips android.util.Log).
 * Safely swallows unmocked android.util.Log calls during pure JVM unit tests.
 */
object AppLogger {
    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            runCatching { Log.d(tag, message) }
        }
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) {
            runCatching {
                if (throwable != null) Log.w(tag, message, throwable) else Log.w(tag, message)
            }
        }
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) {
            runCatching {
                if (throwable != null) Log.e(tag, message, throwable) else Log.e(tag, message)
            }
        }
    }
}
