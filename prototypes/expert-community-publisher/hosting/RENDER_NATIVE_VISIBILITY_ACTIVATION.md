# Pointify native Preview account visibility
Only this Render Preview service may serve the native privacy endpoints. The existing
Expert/health startup is unchanged when privacy is unavailable. No deploy flag can
supply an authority or override an incomplete ownership check.

## Android contract already present in PR 95

The signed Preview package is `com.alroy.pointify.preview`. Its immutable Community
asset may select `enableNativeVisibility: true` and the exact
`nativeVisibilityOrigin: https://pointify-expert-preview-backup.onrender.com`.
Do not enable this asset simply because a server is healthy. The existing client
does its native challenge/signature exchange in the foreground for the verified
account, then renders Hide/Restore only after an authoritative visibility review.
No service OAuth credential belongs in the APK.

## Deployment approval record (leave unset until each item is reviewed)

`render/render-gunicorn.conf.py` leaves `REVIEWED_VISIBILITY_INPUTS` unset. The
assembler in `render/preview_visibility_activation.py` accepts a typed record
from separately reviewed host code with:

- The actual signed Preview certificate SHA-256 and matching Android version
  code. The server trusts only those exact values and a fresh Google key
  attestation status feed. A debug certificate or app-controlled URL cannot
  substitute for this.
- One separately authorized Preview Identity Toolkit credential with scope
  `https://www.googleapis.com/auth/identitytoolkit` and
  `firebaseauth.users.get` on the Preview project. Inject a reviewed token
  supplier and its explicit authority into the runtime. A database-conditioned
  Render/Vercel writer is **not** this authority. No broad Firebase/Owner role,
  user token, new key, environment authority fallback, or auth-write access.
- The existing separately authorized Preview Firestore writer supplier, reviewed
  bounded Spark receipt limits and cleanup, and a storage-readiness check that
  reflects the exact permitted marker/receipt/counter transactions. No parallel
  database or paid service is implied.
- A separately validated trusted TLS ingress adapter for the exact Render service.
  Render terminates TLS at its edge; do not treat a client-provided forwarded
  header as evidence by itself.
- Verified ownership coverage of existing and new user publications across both
  live provider revisions and all reachable public read paths. A complete
  operator audit and a demonstrated writer fence must produce reviewable
  positive evidence. The request-serving runtime must be able to revalidate that
  evidence transactionally without collection-wide access. The callbacks for
  audited scope and the specific verified owner cannot be replaced by an empty
  feed, metadata-only census, or a constant Boolean. If legacy ownership is
  unresolved, keep the feature unavailable rather than hiding only newer work.

Pin the Firestore update time of the audited `config/expertRecipeQueue`
document. The actual strict-attribution setting must be true. The assembler
rejects a missing field or changed update time and rechecks the reviewed scope
and current owner in the native receipt/visibility transaction. A changed
policy is a break in approval, not a reason to silently fall back.

## Final Preview acceptance once real review is complete

Use the same exact reviewed Render deployment configuration and signed Preview
APK. First verify normal Expert/health behavior and that a missing approval
leaves privacy routes unavailable. Then prove a disposable verified Preview
account can review, hide and restore only its own eligible public items, while
a separate account and the private backup are unaffected. Exercise both public
media origins and the vector public reads before calling the app ready.
Do not enable a production target or claim that packaging or emulator results
prove real account authorization.
