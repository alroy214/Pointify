# Pointify — mandatory UI acceptance brief
Owner-requested corrections, 2026-12-08. Applies to PR #43 and follow-up work.
Read this entire brief before changing UI. Green CI is not visual acceptance. Acknowledge each section ID in the PR with implementation files and actual screenshots. Preserve the existing glass / Material 3 language, local studio, signing, saved designs and API 29+. No unrelated features or new design system.

## NAV — navigation
- Retain Home, Pointers, Customize, Community, Settings, with recognizable people icon for Community. Keep existing glass, restrained gradient/border and animated selection.
- Center the entire vertical rail relative to the available viewport, accounting for insets, not scrolling content. Center compact horizontal navigation too. Correct endpoint clearance: the selected pill needs consistent internal margins, including first/last destinations. Do not shift icons/labels when selection changes.
- Keep current icon sizes and reasonable spacing unless measured issues require change. Preserve accessible touch/mouse/keyboard targets, RTL and animation. Scroll navigation only if it cannot fit. No unnecessary redesign.

## HOME — Community showcase
- Home Community section and navigation tab have different purposes; keep both. Small Explore action plus real horizontal design carousel before Settings; no redundant oversized navigation button.
- Real rendered pointer previews, creator and title; compact consistent cards. Public star rating separate from local heart. Star reflects selection/count, optimistic update/rollback, consistent with detail. Guest can browse/download and heart; sign-in only for account actions.
- Heart imports validated design without applying it, without duplicates, preserves attribution; unheart removes favorite, not design. Initial skeleton only, no spinner/Loading label. Empty catalog gets compact useful invitation to publish, not an access gate. No invented designs.

## DISC — discover
- One continuous vertical scroll: Discover, My designs, My profile. No separate My designs route, redundant back to gallery, permanent giant refresh button, repeated heading, or account-navigation detour. Details and publication may use focused surfaces.
- Compact search "Search designs" (not "Search loaded designs"), categories, sort and pull-to-refresh. Adaptive grid with actual design cards. Directly below filters show meaningful distinct states for empty catalog, no results, offline, and genuine errors; Discover must not disappear into My designs.
- Tablet/DeX responsive centered bounded content, consistent insets and typography. Avoid fields/buttons stretched across the entire tablet. Use existing design tokens; align cards, headings and controls. Compact screens fit naturally. No redundant status paragraphs or giant empty boxes.

## OWN — My designs
- Compact section title and obvious Publish action with owned cards. Empty state friendly, actionable and visually balanced; not a generic giant person icon with no action. Update after publish/hide, no duplicate reads. Guests may be prompted to sign in for publishing, not browsing.
- Retain source selection, validation, ownership, publication consent, no implicit apply.

## PROFILE — profile card
- "My profile" heading FIRST, followed by identity card with centered avatar, display name, @handle and sign-out/account state. No second heading/status below input fields. Default avatar is the same blue mouse cursor for every user, including Google.
- Compact read view with explicit Edit; bounded fields and clear Save when editing, not a permanent registration wall of full-width inputs. Clear inline invalid/taken handle feedback; atomic server uniqueness. Save updates visible identity. Blocked users and sign out available. No biography, DMs or followers.
- Signed-out form: email and password visible, Google below, compact bounded width, password reset. Guests browse first; no giant login wall. Never claim signed in while showing sign-in form. Signed-in account can sign out even when gallery fails.

## AVATAR — custom Pointify artwork (mandatory)
- Replace OS-rendered emoji/glyph placeholders with **24 original, cohesive Pointify illustrated vector avatars**. This is NOT an emoji picker: no Unicode emoji strings, Samsung system emoji, Google emoji, system font glyphs, generic Material icons as final avatar art, or arbitrary downloaded assets. Implement actual bundled drawable vectors (VectorDrawable or equivalent deterministic Compose paths), with previews that are identical on Samsung, Pixel, DeX and different Android versions.
- Recreate the previously approved colorful doodle concept: rounded playful silhouettes, expressive original animal/creature, robot, space, gaming and cursor designs; consistent stroke, visual weight, soft accent colors, subtle depth and centered composition. Existing Pointify lavender/blue/purple visual identity, complementary colorful accents, tasteful colored circular backgrounds. Avoid stock-looking flat emoji or excessive glow. First avatar: blue mouse pointer. Include several distinct illustrated cursor/mouse shapes alongside the characters.
- All 24 shown together in a polished responsive grid; selectable background colors and reset to first default. Keep avatar art separate from background color; store stable avatar ID and validated color (not OS emoji). Coordinate backward-compatible server schema/migration with Work. Do not claim saved custom background colors until server and client support them.
- Allow an existing personal vector-only pointer as avatar, genuinely centered/scaled in a circular colored background. Reject uploaded bitmap/image pointers and Google photos. Selection must visibly preview the same artwork on the profile and in creator context.
- Before implementation approval, provide a contact sheet of the actual 24 drawn assets and device screenshots of grid/default/custom-pointer profile. Original historical avatar reference image is not currently available; recover it if possible. Do not claim pixel-identical matching without it. Use the agreed visual concept rather than substituting Samsung emoji. No placeholder art in delivered APK.

## SOCIAL — stars, hearts, reactions
- Distinct public stars, local favorites, emoji reactions. No text comments, DM or followers; no free-text comment writes on server.
- Quick reactions: 🔥 😍 👏 🤯 🎨 💯; expandable broad standard emoji picker (existing 263-entry allowlist baseline), organized, selected state, one reaction per user/design, change/remove and visible counts. Emoji reactions may use standard emoji; custom profile avatar art must not. Server validates exact allowed values. Keep design reporting/blocking. No extra moderation framework.

## ACCESS — no manual membership
- Guests can immediately browse/download published designs. Email-verified authenticated users can publish, star, react and manage profile without administrator approval. Remove obsolete membership/access-pending UI and checks; never render that as ordinary guest experience.
- Preserve ownership, schema validation, unique handles, emoji restrictions, reporting/blocking, emergency switches and cleanup. Coordinate Preview-only Firebase deployment and enabling public reads/authenticated writes with existing Work task. No Production, billing or existing user data changes. True service errors must remain truthful.

## CACHE — stable and efficient
- Shared catalog state Home/Community; no repeated reads or flashes on tab switch. Preserve loaded content during refresh, skeleton only first uncached load. Retain previously viewed public content during connection failure with subtle offline marker; no cache shows compact offline state/retry. Clear protected data on access denial/logout/account change. Do not claim disk persistence unless tested.
- Hydrate existing star state and synchronize counts/heart state. Avoid wiping valid data on unrelated failures.

## RESET — Customize
- Remove misplaced floating Reset control on the left of Customize. Integrate reset into the editor's natural action area, aligned with relevant controls, with existing confirmation/behavior. No floating orphan button; no change to reset semantics or accidental factory reset.

## VERIFY — definition of done
- Before editing: acknowledge NAV, HOME, DISC, OWN, PROFILE, AVATAR, SOCIAL, ACCESS, CACHE, RESET, VERIFY in PR #43, link this document and map each to intended implementation. If another agent is working, synchronize without overwriting.
- Before claiming completion: report each requirement as PASS / FAIL / NOT VERIFIED with exact commit and evidence. Screenshots of actual running APK, not mockups: tablet/DeX rail including first and last selections; Customize reset; Home populated and empty; Community Discover empty/populated; compact profile read/edit; actual 24 custom avatar assets/grid, blue default and vector avatar; guest vs signed-in; mobile compact layout. Check RTL, keyboard/mouse/touch, caching and failure states.
- Run applicable static quality, compilation, unit tests and instrumentation; check exact-head CI and signed Preview APK. Device visual acceptance remains separate from CI. Avoid repeated expensive CI for documentation-only changes and batch code work. Never bypass gates or merge until owner approves. Do not add scope or invent success.

## Owner visual correction (2026-12-08)
The five owner-provided mockups are binding: small pastel outline symbols centered in circular tinted tiles (not multicolor filled doodles); selected ring; compact Discover cards with separate star/heart; illustrated My designs empty state with publish CTA; Home online/offline/empty/guest/skeleton. Preserve RTL and localize labels. Both rail and bottom navigation must support continuous direct drag/scrubbing, a full icon-and-label selection capsule, subtle depth and hover/press motion. Real backdrop blur is explicitly NOT required. Include page and Home card entrance motion. Do not confuse code implementation with device acceptance.

## Staged integration after Preview 44
Short wide windows fall back to bottom navigation when the rail cannot fit inside safe insets. Home startup shows a skeleton before the host is ready; guest browsing and failure notices are explicit. Visible cards hydrate own-star state, share optimistic ratings and restore previous state on failure. Details reconcile both feeds. Regression coverage includes guest no-write/no-hydration, failed optimistic mutation and detail-to-home reconciliation. **Not verified until this revision passes CI and device checks.**
Avatar background persistence is intentionally not enabled: the Firestore profile allowlist at the inspected rules revision requires exactly displayName, handle, doodle, avatarPointer and updatedAt. Adding backgroundIndex requires a separately reviewed and deployed Preview-only schema/rules migration, including backward compatibility and emulator tests. Do not introduce a client control that fails on Save. Production and billing remain untouched.

## Avatar background completion (2026-12-08)
Owner published the optional `backgroundIndex` (integer 0..7) profile rule in Preview Console. Client persists the explicit selection, omits the field on reset, preserves the existing automatic doodle tint for legacy profiles, and reuses the renderer in verified creator details. Exact rules mirrored on the community backend branch at 7f3785764b3f19096f83781e908c0c7ac6bc90b0. App CI and emulator/device verification remain pending; no production change.

## Identity correction (owner, 2026-12-08)
Supersedes earlier display-name requirements: use only `@handle` in community UI, with no real names, email, Google names, or invented member aliases. Keep legacy required `displayName` field equal to handle on new profile saves for compatibility; no server rules or existing records changed by this client commit. Guest attribution is omitted until a separately approved public handle-only access mechanism exists. Existing cached/server names require separate migration review; this is not a database privacy migration.

## No user-generated text (owner requirement, 2026-12-08)
Supersedes previous text/identity requirements. No community free-text input or upload: generated allowlisted handle, canonical required legacy name equal to handle, slot-derived title (Pointer 1..10), empty description/report details, fixed enum values and emoji. Search remains local, local saved design names remain local; authentication credentials are separate from community metadata. The UI must not display legacy free-text labels. Existing stored free text is not removed by this change; migration and preview server rules validation/deployment are separate required gates. Public guest handle attribution remains unavailable under private profile rules; do not expose old profiles wholesale. No Production or billing change.
