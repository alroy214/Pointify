# Error Prone's IncompatibleModifiers annotation references a javac-only enum.
# It is compile-time metadata and is not used by Android instrumentation.
# Scope suppression to the test APK only.
-dontwarn javax.lang.model.element.Modifier
