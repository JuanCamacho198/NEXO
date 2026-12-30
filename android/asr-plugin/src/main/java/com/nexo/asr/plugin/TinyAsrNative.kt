package com.nexo.asr.plugin

/**
 * JNI bridge to `libnexo_tinyasr.so` (`android/tinyasr-jni`).
 *
 * Library loading is wrapped defensively so host JVM unit tests (`testDebugUnitTest`)
 * and builds without the compiled `.so` degrade gracefully instead of throwing
 * `UnsatisfiedLinkError` during class initialization.
 */
object TinyAsrNative {
    private const val LIB_NAME = "nexo_tinyasr"

    val isLibraryLoaded: Boolean
    val loadError: Throwable?

    init {
        var loaded = false
        var failure: Throwable? = null
        try {
            System.loadLibrary(LIB_NAME)
            loaded = true
        } catch (err: UnsatisfiedLinkError) {
            failure = err
        } catch (err: SecurityException) {
            failure = err
        }
        isLibraryLoaded = loaded
        loadError = failure
    }

    @JvmStatic
    external fun nativeVersion(): Int

    @JvmStatic
    external fun nativeLoad(
        asrPath: String,
        vadPath: String,
        paraPath: String?,
        lidPath: String?,
        threads: Int,
    ): Long

    @JvmStatic
    external fun nativeRelease(modelsHandle: Long)

    @JvmStatic
    external fun nativeSupportedLangs(modelsHandle: Long): Array<String>

    @JvmStatic
    external fun nativeDetectLanguage(
        modelsHandle: Long,
        pcm16k: FloatArray,
    ): String?

    @JvmStatic
    external fun nativeStartSession(
        modelsHandle: Long,
        language: String?,
        beam: Int,
    ): Long

    @JvmStatic
    external fun nativePushPcm(
        sessionHandle: Long,
        pcm16k: FloatArray,
    ): Array<TinyAsrWord>

    @JvmStatic
    external fun nativeFinishSession(sessionHandle: Long): Array<TinyAsrWord>

    @JvmStatic
    external fun nativeCloseSession(sessionHandle: Long)
}
