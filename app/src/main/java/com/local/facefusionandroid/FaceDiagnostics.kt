package com.local.facefusionandroid

import android.os.Build
import android.os.SystemClock

/** Bounded, process-local diagnostics. Never store photo data, URIs, or exception messages. */
internal object FaceDiagnostics {
    private val events = ArrayDeque<String>()

    @Synchronized
    fun add(message: String) {
        if (events.size >= 100) events.removeFirst()
        events.addLast("${SystemClock.elapsedRealtime()}ms  $message")
    }

    fun failure(stage: String, error: Exception) {
        val code = (error as? ai.onnxruntime.OrtException)?.code
        add("$stage: ${error.javaClass.simpleName}${code?.let { " ($it)" } ?: ""}")
    }

    @Synchronized
    fun snapshot(version: String): String =
        "幻颜 $version · ${Build.MANUFACTURER} ${Build.MODEL} · Android API ${Build.VERSION.SDK_INT}\n" +
            events.joinToString("\n").ifEmpty { "尚无诊断事件。请选择参考照片复现。" }
}
