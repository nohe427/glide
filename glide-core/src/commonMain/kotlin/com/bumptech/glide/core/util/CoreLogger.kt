package com.bumptech.glide.core.util

import kotlin.concurrent.Volatile

/**
 * Multiplatform logging SPI that decouples `:glide-core` from platform logging frameworks such as
 * `android.util.Log`.
 *
 * By default this uses a zero-allocation no-op [Backend]. Platform adapters (Android, JVM, Apple,
 * WasmJs) or tests may install a custom [Backend] via [setBackend].
 */
@Suppress("TooManyFunctions")
public object CoreLogger {
    /** Verbose log level, matching `android.util.Log.VERBOSE`. */
    public const val VERBOSE: Int = 2

    /** Debug log level, matching `android.util.Log.DEBUG`. */
    public const val DEBUG: Int = 3

    /** Info log level, matching `android.util.Log.INFO`. */
    public const val INFO: Int = 4

    /** Warning log level, matching `android.util.Log.WARN`. */
    public const val WARN: Int = 5

    /** Error log level, matching `android.util.Log.ERROR`. */
    public const val ERROR: Int = 6

    /** Platform logging backend implementation. */
    public interface Backend {
        /** Returns `true` if messages at [level] for [tag] should be emitted. */
        public fun isLoggable(tag: String, level: Int): Boolean

        /** Emits a log entry at [level] with [tag], [message], and optional [throwable]. */
        public fun log(level: Int, tag: String, message: String, throwable: Throwable? = null)
    }

    private object NoOpBackend : Backend {
        override fun isLoggable(tag: String, level: Int): Boolean = false

        override fun log(level: Int, tag: String, message: String, throwable: Throwable?) {
            // No-op by default until a platform backend is installed.
        }
    }

    @Volatile private var backend: Backend = NoOpBackend

    /** Installs a custom logging [newBackend], or restores the no-op backend if `null`. */
    public fun setBackend(newBackend: Backend?) {
        backend = newBackend ?: NoOpBackend
    }

    /** Restores the default no-op logging backend. */
    public fun resetBackend() {
        backend = NoOpBackend
    }

    /** Returns `true` if [tag] is loggable at [level]. */
    public fun isLoggable(tag: String, level: Int): Boolean = backend.isLoggable(tag, level)

    /** Logs a [VERBOSE] message. */
    public fun v(tag: String, message: String, throwable: Throwable? = null) {
        backend.log(VERBOSE, tag, message, throwable)
    }

    /** Logs a [DEBUG] message. */
    public fun d(tag: String, message: String, throwable: Throwable? = null) {
        backend.log(DEBUG, tag, message, throwable)
    }

    /** Logs an [INFO] message. */
    public fun i(tag: String, message: String, throwable: Throwable? = null) {
        backend.log(INFO, tag, message, throwable)
    }

    /** Logs a [WARN] message. */
    public fun w(tag: String, message: String, throwable: Throwable? = null) {
        backend.log(WARN, tag, message, throwable)
    }

    /** Logs an [ERROR] message. */
    public fun e(tag: String, message: String, throwable: Throwable? = null) {
        backend.log(ERROR, tag, message, throwable)
    }
}
