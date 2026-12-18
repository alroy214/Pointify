# Shared Android practices: language and appearance

**Status:** 0.1.0 pilot source, not yet consumed by any app or released as a dependency. Issue [#280](https://github.com/alroy214/Pointify/issues/280) tracks adoption.

| Practice verified in Pointify source | Canonical policy | App boundary |
| --- | --- | --- |
| Language picker offers System and bundled translations. Legacy Hebrew (`iw`) means `he`. | `normalizeLocaleTag` reads safely and matches the app's exact advertised tags. `isSupportedLocaleSelection` is the explicit-write guard. | The app owns strings, locale labels, RTL resources, locale persistence, and Android locale APIs. |
| System, light, and dark are independent of wallpaper colors. | Stable theme/color wire values, app-selected migration fallbacks, and independent `resolveDarkTheme` and `useDynamicColors` decisions. | Compose and Material Views retain separate palettes, custom accents, and rendering. Dynamic colors take effect from API 31; unsupported devices use app colors without changing the setting. |

The Pointify references are `AppLanguage.kt`, `AppLanguageRow.kt`, and the theme selection in `MainActivity.kt`. This module extracts decision rules, not Android integration or identical appearance across apps. Locale validation is deliberately stricter than Android's permissive parser and avoids enabling translations an app has not advertised.

## Migration and integration checklist

1. Keep each app's existing keys and defaults. Map known legacy values in the app adapter; do not reinterpret an old Boolean or enum ordinal using a new spelling. Unknown or unavailable saved values can fall back for rendering, not for writes. Only write after an explicit valid choice; the empty string alone means an explicit choice of System.
2. Keep localization with each app. Pointify's API 33+ `LocaleManager` and earlier context path are evidence, not a required Activity base class. A View/AppCompat consumer can use its native locale implementation. Add a shared Android adapter only if both supported host styles need the same implementation.
3. Import the source package from a single reviewed full commit SHA or a single immutable JAR. Do not copy Java files into consumer repositories, fetch an unpinned branch, or auto-update independently.
4. Keep the verification script as the portable contract. `bash shared/android-preferences/verify.sh` builds a Java 8 JAR with a JDK 17+ and runs an external test caller against the JAR, then prints its SHA-256. No Android tools, credentials, or package service are needed.
5. Before recording adoption, require one consumer PR per app, each pinned to the same verified module SHA/artifact hash. Each adapter should test API 30/31 colors and API 32/33 locale switching (or justified nearest supported boundaries), process recreation, a bundled LTR language and Hebrew RTL when bundled, reset to System, legacy preference retention, and reopening the settings entry point. Run a compile with the exact production Kotlin or Java adapter, not a local stub. The first consumer matrix belongs to the linked adoption issues; it does not run in this JVM-only pilot.

## Avoiding drift

One policy change goes to #280's canonical module, with a characterization test first; then consumers take a deliberate pinned upgrade in their issue-linked PRs. Keep UI choice IDs and cross-version behavior tests in the policy contract, but put translations and visually distinct components in each app. Review an update against all consumer baselines before treating the new module version as ready. A later release decision should freeze an immutable version and checksum and choose a shared dependency channel that does not mix with Pointify's APK update feed. Until then there is no publication and no runtime dependency.
