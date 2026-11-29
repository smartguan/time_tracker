package com.timetracker.app.logging

import android.util.Log
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.AttentionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Lightweight structured logger that writes to both Android Logcat and the local JSON `app_logs.json`
 * collection so critical traces and edge-case errors are queryable in future iterations.
 */
interface TelemetryLogger {
    fun trace(tag: String, message: String, metadata: Map<String, Any?> = emptyMap())
    fun info(tag: String, message: String, metadata: Map<String, Any?> = emptyMap())
    fun warn(tag: String, message: String, metadata: Map<String, Any?> = emptyMap())
    fun error(tag: String, message: String, throwable: Throwable? = null, metadata: Map<String, Any?> = emptyMap())
}

class AppLogger(private val store: AttentionStore) : TelemetryLogger {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun trace(tag: String, message: String, metadata: Map<String, Any?>) =
        log("TRACE", tag, message, metadata)

    override fun info(tag: String, message: String, metadata: Map<String, Any?>) =
        log("INFO", tag, message, metadata)

    override fun warn(tag: String, message: String, metadata: Map<String, Any?>) =
        log("WARN", tag, message, metadata)

    override fun error(tag: String, message: String, throwable: Throwable?, metadata: Map<String, Any?>) {
        val merged = metadata.toMutableMap()
        if (throwable != null) {
            merged["exception"] = throwable::class.java.simpleName
            merged["exceptionMessage"] = throwable.message ?: ""
        }
        log("ERROR", tag, message, merged, throwable)
    }

    private fun log(
        level: String,
        tag: String,
        message: String,
        metadata: Map<String, Any?>,
        throwable: Throwable? = null
    ) {
        val json = runCatching { JSONObject(metadata).toString() }.getOrDefault("{}")
        val logTag = "TT/$tag"
        when (level) {
            "ERROR" -> Log.e(logTag, "$message $json", throwable)
            "WARN" -> Log.w(logTag, "$message $json")
            "INFO" -> Log.i(logTag, "$message $json")
            else -> Log.d(logTag, "$message $json")
        }
        scope.launch {
            runCatching {
                store.insertLog(
                    AppLogEntity(
                        level = level,
                        tag = tag,
                        message = message,
                        metadataJson = json
                    )
                )
            }
        }
    }
}

object NoOpLogger : TelemetryLogger {
    override fun trace(tag: String, message: String, metadata: Map<String, Any?>) = Unit
    override fun info(tag: String, message: String, metadata: Map<String, Any?>) = Unit
    override fun warn(tag: String, message: String, metadata: Map<String, Any?>) = Unit
    override fun error(tag: String, message: String, throwable: Throwable?, metadata: Map<String, Any?>) = Unit
}
