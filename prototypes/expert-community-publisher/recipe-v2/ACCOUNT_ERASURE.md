# Account erasure core: integration gates

This Preview-only library intentionally has no HTTP route, live Firestore/Auth
adapter, unattended wake, or production deletion. The fake account tests provide
an execution proof of the state machine, not proof of provider cleanup.

A real deployment must implement all of these contracts before exposing Delete:

- Token adapter: verify a non-revoked Firebase ID token for the exact Preview
  audience/issuer/signature and current user, pass trusted `auth_time` (not token
  issue time), verified e-mail, and authorize a distinct explicit Delete request.
  The existing Expert adapter drops `auth_time`; a client boolean cannot replace it.
- Durable operation store: atomically bind an internal non-public job key,
  original immutable Firebase Auth creation identity, and set both
  `communityAccountVisibility/{sha256(uid)}` and
  `communityVectorAccountVisibility/{uid}` to erasing before starting cleanup.
  Preserve replays; check unique lease token, expiry and original identity inside
  each write. Missing write-lane fencing must prevent opening the route.
- Cleanup adapter: sweep owner profile/handle data, vector payload and own
  posts, outgoing stars/reactions with atomic public-count adjustment, private
  backup, Expert slots/trusted jobs/private reviews/owner quota/public media/
  recent projections and legacy mounts identified in ACCOUNT_PRIVACY.md. One
  bounded stable-key page (25 records) per lease. Never trust a client owner/path,
  skip an unproven category, or mutate other people's designs/backups.
- Verify adapter: independently inspect every phase for absence and its related
  count/projection consistency; paginate and surface residual data. Earlier
  writes remain fenced during verification and Auth removal. Any unresolved
  evidence blocks completion and requires an authorized repair/retry, not a
  report of success.
- Auth adapter: provider administrator authority **only** for the isolated
  Preview project. Preserve lease/original identity binding across retry and
  demand absent verification, no call to Auth deletion before all data verifies.
  Existing Firestore data scope is insufficient. A lost Auth response must be
  replay-safe. Prefer short-lived, independently authenticated minimal receipt
  rather than keeping UID and other account PII in long-lived operation history.

Do not ship or advertise deletion until disposable emulator accounts cover all
adapter phases, required mappings are proven, retention of security/audit and
shared statistics is decided, and the authenticated result can be delivered
after Firebase Auth removal. Local designs/files are never part of this service.
