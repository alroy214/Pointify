# Persisted JSON uses enum names; preserve names and constants across optimized updates.
-keep enum com.alroy.pointify.core.Shape { *; }
-keep enum com.alroy.pointify.core.ThemeMode { *; }
# SamsungEngine reflects on Android framework classes, not app classes.
# No blanket keep rule is needed for the OEM framework method.

# Narrow ABI for optional Enabler interception; no dependency or management API.
-keep class com.alroy.pointify.engine.EnablerStatus { public static boolean isActive(); public static boolean isSupported(); }
# Preserve descriptor types as well as the reflected methods (EngineResult return type).
-keep,includedescriptorclasses class com.alroy.pointify.engine.SamsungEngine {
    public boolean getAvailable();
    public com.alroy.pointify.engine.EngineResult apply(android.view.PointerIcon);
    public com.alroy.pointify.engine.EngineResult restore();
}

# Enabler returns the existing Submitted singleton from the intercepted engine.
-keep class com.alroy.pointify.engine.EngineResult$Submitted { public static final com.alroy.pointify.engine.EngineResult$Submitted INSTANCE; }

# Explicit rejected/uncertain mutation outcome from the optional Enabler hook.
-keep class com.alroy.pointify.engine.EngineResult$Failed { public <init>(java.lang.String); }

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

# ML Kit uses Firebase's manifest-based component discovery. Older transitive
# firebase-components versions may lack the constructor/registrar consumer rules.
# Same failure family as googlesamples/mlkit#1018. Keep the reflective entry points,
# not the entire Firebase/ML Kit dependency graph. Runtime gate must verify this.
-keep class * implements com.google.firebase.components.ComponentRegistrar { void <init>(); }
-keep,allowshrinking interface com.google.firebase.components.ComponentRegistrar

# Isolated updater proof: pin only the diagnostic marker class for APK inspection.
-keep class com.alroy.pointify.UpdateDiagnosticLog { *; }
