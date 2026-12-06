# Implementation scope
1. Samsung Native only, Android 15+, capability detection, no services for uniform pointer. Verify force-stop persistence and contextual pointers physically.
2. Optional Smart Transition only for multiple displays needing different sizes. Research Samsung listener/display getter and per-display native bitmap route. No DUMP polling in initial manifest.
3. Complete UI, image import, favorites, responsive layouts, localization and credits.
4. Root backend for other devices later; separate distribution, no accessibility capture or compatibility overlay. Generic non-root AOSP remains research.
5. Permanent signing, certificate verification, Samsung physical tests, API 35–37, release review. Pointer Lab after 1.0.

Final application ID and project license require owner review. Existing CustomCursor untouched.
