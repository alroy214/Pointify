# Persisted JSON uses enum names; preserve names and constants across optimized updates.
-keep enum com.alroy.pointify.core.Shape { *; }
-keep enum com.alroy.pointify.core.ThemeMode { *; }
# SamsungEngine reflects on Android framework classes, not app classes.
# No blanket keep rule is needed for the OEM framework method.
