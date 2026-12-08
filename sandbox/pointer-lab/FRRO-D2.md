# D2: framework hand asset and reference check

D1 run 47973831784: scalar registered and removed, memfd created and sized, idmap denied read/write on appdomain_tmpfs, registration failed, original lookup restored. No policy change.

AOSP android-16.0.0_r1 FabricatedOverlay.java generateFabricatedOverlayInternalEntry validates integer values within TYPE_FIRST_INT..TYPE_LAST_INT, excluding TYPE_REFERENCE; the String overload also excludes references. D2a checks the public/internal Builder's normal validation behavior on API36; no reference overlay is registered even if unexpectedly accepted. D2b tests the documented AssetFileDescriptor overload (offset/length supported in FabricatedOverlay.java and idmap2 FabricatedOverlay.cpp), using an existing read-only framework hand PNG. This is not a custom user image and does not change security policy. If the framework PNG is compressed or inaccessible, the test is inconclusive for transport. Register/enable/lookup/unregister plus scalar control and rollback are the same protocol as D1. If lookup succeeds, D3 still needs visible pointer and cache refresh tests; custom dynamically generated PNG remains unproven. No SELinux relaxation, relabeling, hidden transaction construction, Xposed or Zygisk. One disposable API36 AVD only.

Sources: https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/content/om/FabricatedOverlay.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/cmds/idmap2/libidmap2/FabricatedOverlay.cpp
