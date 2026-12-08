# Bounded vector prototype

Independent of Nano inference, Pointify production/editor and #23. V1 is a compact whitespace-delimited format, not SVG or executable content. No new runtime dependencies.

Header: V1 sizeDp hotspotX hotspotY. Size 16–64; coordinates integer 0–96.
Each subsequent line is a filled layer: F RRGGBB followed by absolute M/L/Q/C/Z commands. M starts a contour; Z closes it. At least two drawing commands and non-collinear points per contour. Even-odd fill supports holes. Maximum 3 layers, 24 commands total and 768 characters. No arbitrary transforms, arcs, gradients, strokes, opacity or external resources yet. Layer order is back to front. Invalid input is rejected, never partially rendered. Native Canvas rasterizes the validated geometry into a bounded transparent bitmap with an in-bounds hotspot for eventual Android PointerIcon use.

Example (rocket):

    V1 32 48 0
    F 202030 M 48 0 Q 80 24 70 64 L 48 90 L 26 64 Q 16 24 48 0 Z
    F EEEEEE M 48 12 Q 65 30 60 56 L 36 56 Q 31 30 48 12 Z
    F FF6633 M 37 68 L 59 68 L 48 96 Z

The parser and native renderer are intentionally not connected to AI or UI in this first increment. Degenerate geometry checks are conservative, not a proof of visible filled area (self-intersections/cancellation can still produce empty shapes). Unit tests use hand-authored fixtures; instrumented tests assert actual Android Canvas pixels, transparency, layering, holes and hotspot. The isolated vector workflow does not publish APKs or require a working Nano SDK. Debug renderer instrumentation and optimized unit tests do not establish optimized APK rendering or model quality. Future work: visible preview, measured incremental size, model output and editor compatibility.
