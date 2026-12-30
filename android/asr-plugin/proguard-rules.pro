# Keep sherpa-onnx JNI classes and native methods intact.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Keep TinyASR JNI bridge and data classes intact.
-keep class com.nexo.asr.plugin.TinyAsrNative { *; }
-keep class com.nexo.asr.plugin.TinyAsrWord { *; }

# Keep AIDL contract interfaces and stubs intact.
-keep class com.nexo.asr.contract.** { *; }
