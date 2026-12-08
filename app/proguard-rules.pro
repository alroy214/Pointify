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
