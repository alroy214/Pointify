# The ARM64 library exports these exact JNI symbols. Preserve names only here.
-keep class com.alroy.pointify.designer.offline.SdTurboCpu {
    private native byte[] generateRgbNative(long, byte[], byte[], long);
    private native void cancelNative(long);
}

# ONNX Runtime reflects across its JNI boundary. Official Android guidance:
# https://onnxruntime.ai/docs/build/android.html#note-proguard-rules-for-r8-minimization-android-app-builds-to-work
-keep class ai.onnxruntime.** { *; }
