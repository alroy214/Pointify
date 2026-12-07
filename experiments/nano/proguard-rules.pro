# Temporary SDK-scoped compatibility mitigation for #31.
# Debug inference worked, but an R8-optimized APK failed on physical hardware.
# Chromium documents ML Kit GenAI Prompt ServiceLoader optimization limitations:
# https://chromium.googlesource.com/chromium/src/build/+/refs/heads/main/android/gyp/proguard.py
# Preserve the prompt SDK's loader/provider implementations and their names.
# This is a testable mitigation, not a proven root cause; narrow after device evidence.
-keep class com.google.mlkit.genai.prompt.** { *; }
-keep class com.google.android.gms.internal.mlkit_genai_prompt.** { *; }

# Keep shared GenAI provider/transport implementations for the same runtime boundary.
-keep class com.google.mlkit.genai.common.** { *; }
-keep class com.google.android.gms.internal.mlkit_genai_common.** { *; }

# Java Lite uses reflection on generated message fields. Upstream guidance:
# https://github.com/protocolbuffers/protobuf/blob/main/java/lite.md
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }

# No global -dontoptimize, -dontshrink, -dontobfuscate or warning suppression.
# All other code and resources remain eligible for R8 optimization.
