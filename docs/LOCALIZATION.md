# Localization contributions

## Status and ownership

English in each module's default `res/values/strings.xml` is the source language. Pointify Studio currently has no separate translated resource directory on Main. Enabler has an existing Hebrew (`values-iw`) translation; preserve it, but a fresh linguistic and device review has not been recorded here. The machine-readable [status inventory](localization-status.json) distinguishes existing review-pending translations from reviewed translations. Do not advertise a review-pending locale as fully supported. Maintainer: [Eitan Alroy](https://github.com/alroy214); native-language reviewers volunteer through the PR and the maintainer approves final status. No new language is required for V1.

## Where and how to contribute

Use GitHub issues and focused PRs. This keeps review, history, checks and ownership in the existing repository, requires no additional account or paid service, and is simpler at the current scale than a hosted translation platform (e.g. Weblate or Crowdin). Reconsider a platform if the number of active translators makes PR coordination difficult.

1. Open an issue or comment on the existing localization issue with the module, locale and whether you can translate or review. Coordinate before duplicating work.
2. Branch from Main. Translate default resources into the appropriate Android locale directory, e.g. `values-fr`; use Android locale qualifiers for regional/script variants. Keep partial or machine-assisted drafts in a draft PR, not in a released APK. Declare machine assistance and request a fluent human review.
   - For an AI-assisted proposal use the title prefix `ai generated - `, followed by the language and scope. AI-assisted proposals go through the same review flow, not a separate demo screen.
   - Put the module/locale, source revision, coverage, AI assistance, review status and check results in the PR. Track the proposal in #66 and keep the language inventory in sync when the locale is complete.
   - Keep partial work in a draft PR. Do not fill untranslated keys with English placeholders or advertise unreviewed translations as supported.

3. Preserve resource names, XML escaping, positional formatting (%1$s, %2$d, %%), array order, Android plural rules and meaningful accessibility labels. Never translate stable IDs, package names, file extensions, test tags, diagnostic codes or cursor coordinates. Use Pointify, Enabler, DeX and Preview consistently. Use “pointer” for the system mouse pointer, “design” for a saved editable pointer, and distinguish Save from Apply. Do not silently alter English source meaning.
4. Run `python3 scripts/check-localization.py` and `python3 scripts/test-localization.py`. New locale directories must be declared in the inventory and complete before merge. Android Lint/build still check resource syntax and packaging. Missing translations at runtime use Android's default resource fallback; do not add duplicate English placeholders just to satisfy the gate.
5. Provide screenshots or device notes for Home, Library, Customize, Settings and applicable Enabler/Community screens, covering narrow and wide layouts, long strings, RTL where appropriate, locale switching (system language, cold launch and configuration change), keyboard focus/navigation and TalkBack labels. Check plural examples and formatted values. Native pointer artwork and hotspot coordinates must not mirror.
6. A fluent reviewer checks terminology and natural language; the maintainer checks evidence, CI and approval. Only then update the locale status to `reviewed` and describe it as supported. Keep corrections in focused PRs. The current existing Hebrew translation can stay review-pending until its review is recorded; do not remove existing resources.

The gate checks source/locale coverage, duplicate names, resource types, format indexes/types, plural structure and array length. It does not prove translation quality, Android resource compilation, screen fit or accessibility. It covers the Main Studio and Enabler source sets; extend the inventory/gate when separate Community modules are integrated. No new app permission, UI, service or translation dependency is needed.

## Hebrew and Spanish demos (not shipped)

The [Hebrew XML](localization-examples/values-iw/strings.xml) and [Spanish XML](localization-examples/values-es/strings.xml) live under `docs/`, outside every APK. These seven-resource samples include both Save and Apply, a TalkBack label, a plural and a four-argument display line. They are partial, machine-assisted examples awaiting human review, not supported locales. Android's Hebrew example uses the existing legacy folder spelling `values-iw` (language code `he`).

Export a copy for editing outside the repository, then check only the demo subset:

```sh
mkdir -p /tmp/pointify-localization/values-iw /tmp/pointify-localization/values-es
python3 scripts/localization-demo.py he > /tmp/pointify-localization/values-iw/strings.xml
python3 scripts/localization-demo.py es > /tmp/pointify-localization/values-es/strings.xml
python3 scripts/localization-demo.py he --directory /tmp/pointify-localization/values-iw --check
python3 scripts/localization-demo.py es --directory /tmp/pointify-localization/values-es --check
```

For a demo submission, add the checked file back under `docs/localization-examples` in a draft PR linked to [#66](https://github.com/alroy214/Pointify/issues/66). State the language, machine assistance (if any), updated resource names and review evidence. Do not add these partial files to `res/` or declare them in the release inventory. For a full locale contribution, follow the separate checklist above.

For layout review only, use a disposable local build and copy one sample to `app/src/main/res/<locale-folder>/strings.xml`; never commit this test copy. Switch the system locale to Hebrew or Spanish, restart Pointify, then compare Save vs. Apply, TalkBack focus and number/count changes. In Hebrew, use both narrow and wide layouts and inspect the display line with mixed RTL and Latin text (e.g. a width of 24, a name like `DeX 2`, density 1.25 and another label with digits). Confirm controls and reading order follow RTL, while pointer artwork and hotspot do not mirror. Remove the test copy afterward. The demo checker validates format arguments, resources and the presence of actual Hebrew text without directional overrides; it cannot verify rendering, layout, plural phrasing or TalkBack behavior.

## Release acceptance record

For each reviewed locale record the PR, fluent reviewer, tested module/build and device/API, locale-switch result, representative layout/RTL and keyboard/TalkBack result. If evidence is incomplete, keep review pending. V1 need not wait for additional languages.
