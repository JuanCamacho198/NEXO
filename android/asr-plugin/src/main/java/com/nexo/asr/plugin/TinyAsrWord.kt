package com.nexo.asr.plugin

/**
 * Word-level timestamp output returned from TinyASR JNI inference.
 *
 * Field names and constructor signature `(Ljava/lang/String;JJZ)V` are matched
 * directly by `android/tinyasr-jni/src/lib.rs`.
 */
data class TinyAsrWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val join: Boolean,
)
