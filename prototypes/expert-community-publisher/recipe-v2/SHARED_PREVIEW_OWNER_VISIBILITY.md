# Shared Expert V2 owner visibility (source only)
 
This port of #152 uses the exact shared gateway from the Render Preview
deployment branch at `3993cd6fc86b0e153918821a50af782e2bb6d48e`.
The unmodified source SHA-1 is
`57d7c9f11365cc8013251db484c949d8aa64742b`, also the uploaded content ID in
the latest READY Vercel Preview identified during review
(`dpl_4TdaPE3u7G55DT2EPE7LgudPxEZb`). No host bundle, deployment branch or
Firestore setting has been changed by this source draft.

Both known intended hosts use the shared gateway for
`/api/expert/v2/catalog` and `/api/expert/v2/public/<id>`. The gateway's
gated reads use the same Firestore read snapshot for policy/media and the
bounded lookups of its exact trusted owner visibility markers. Absence is
an explicit Firestore missing response, not an omitted or ambiguous marker
lookup response. Hidden, erasing and unrecognized marker states are not
visible. Existing response headers remain no-store. The public feed does
not return owner keys. Trusted new publication binds ownerKey and checks
visibility in its existing publication/receipt/counter/feed transaction;
no retrofit by replay and no policy change to email eligibility.

When `requireAttributedPublicMedia` is absent/false, genuine pre-attribution
rows remain visible, preserving current compatibility; malformed existing
owner keys are not legacy exceptions. Explicit strict true refuses unknown
owner rows on both read surfaces. This draft does **not** enable that flag,
activate Hide/Restore, perform backfill, or infer a historical owner.

Before enabling user-facing Hide/Restore, independently prove canonical
attribution across the entire allowed catalog (not only the recent feed),
coordinate exact reader/publisher deployment parity on every serving origin,
and refuse/explicitly exclude unresolved legacy records. #168 requires strict
true and its independent attribution verifier; #201 only verifies Auth. Active
Firestore Rules must separately implement the vector/profile/direct-media
boundary, and any configured native V1 or curated owner-placement path must
be fenced or unavailable. This source is not proof of any of those live gates.

The four focused Firestore emulator cases use the real shared WSGI with
synthetic local records. Run the disposable multi-project emulator (for
example port 8971), with the existing publisher directory on PYTHONPATH:
`POINTIFY_V2_EMULATOR_PORT=8971 PYTHONPATH=.. python -m unittest -v test_shared_expert_visibility_emulator`.
