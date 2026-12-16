# Pointify #95 Preview handoff

The signed final #95 build is [Preview 778](https://github.com/alroy214/Pointify/releases/tag/pointify-pr-95-49677469474-1), source `3fab0f1f1fa7bdad5137d6691d525189615c26ff`. That signed release is immutable. Code reconciled with main after 778 is a different tree and must not be presented as the same APK.

- Retain the native Firebase cleanup for account-owned social data, curated placements, profile and handle (product path #218, including `f9692f4`). The predecessor fixtures #211, #213 and #193 are evidence, not three additional application runtimes.
- Carry the exact #208 matching Vercel Preview route fix in source. This PR does not deploy Vercel, Render or Firebase.
- Retain #216 as a reference for its PR-number-bound acceptance harness, and #210 as a reference for the older, separately configured Render runtime. Neither replaces the accepted native app path.
- Leave #204 and #205 out of this promotion until the separate Community status review. The post-95 product changes also stay out of this promotion.
