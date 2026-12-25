package com.chiron.core.common

import android.util.Log

private const val FOOD_LOG_TAG = "ChironFood"

/**
 * Best-effort food/calorie diagnostics. Logging must never mask the original failure or
 * break local JVM tests where android.util.Log is stubbed.
 */
fun logFoodFailure(operation: String, error: Throwable) {
    try {
        Log.e(FOOD_LOG_TAG, "$operation failed: ${error.javaClass.name}: ${error.message}", error)
    } catch (_: Throwable) {
    }
}

/** Logs only failures that are not expected input validation problems. */
fun logUnexpectedFoodFailure(operation: String, error: Throwable) {
    if (error is IllegalArgumentException) return
    logFoodFailure(operation, error)
}
