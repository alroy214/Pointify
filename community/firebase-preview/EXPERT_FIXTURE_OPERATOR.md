# Preview-only Expert fixture operator (issue #315)

Use only the already authorized local Google ADC operator and one synthetic
receipt reviewed privately by that operator. Never pass token or account
identifiers in the terminal output. No service identity, role change, release,
Rules deployment or production request is performed by this program.

Receipt JSON has exactly seven fields: `schema` integer 1, `approvedSynthetic`
boolean true, `opaqueId` (lowercase 64-hex gallery index ID), `ownerUid` (only
the approved test account's Firebase UID), `publicationId` (lowercase 64-hex
canonical Expert ID), `sha256` (lowercase 64-hex canonical PNG digest) and
`generation` (positive immutable Firebase Auth creation time in ms).
Keep it local and private. The two hashes have different meanings: `sha256`
inside the receipt pins the uploaded PNG; the independently reviewed hash of
the full receipt file pins the operator's exact input on apply.

PowerShell from an exact reviewed checkout; existing Python 3.10+ with
`google-auth` and `requests` and normal local Application Default Credentials:

    $env:GOOGLE_CLOUD_PROJECT = 'pointify-community-preview'
    $env:PYTHONPATH = "$PWD/prototypes/expert-community-publisher;$PWD/prototypes/expert-community-publisher/hosting"
    Remove-Item Env:FIRESTORE_EMULATOR_HOST,Env:FIREBASE_AUTH_EMULATOR_HOST,Env:GOOGLE_APPLICATION_CREDENTIALS,Env:POINTIFY_PREVIEW_EXPERT_ONE_FIXTURE_WRITE -ErrorAction SilentlyContinue
    py -3 scripts/materialize_firebase_gallery.py --project pointify-community-preview --expert-fixture '<local-reviewed-receipt>'

Only on successful dry-run, after reviewing the exact receipt and receiving
separate apply approval for it, set `POINTIFY_PREVIEW_EXPERT_ONE_FIXTURE_WRITE`
to `1` for this invocation and add
`--apply-expert-fixture '<independently-reviewed-receipt-file-sha256>'`.
Clear the environment setting afterwards. Existing Google IAM authorizes the
operation; neither the receipt nor the environment flag grants authority.

Both modes attest membership of the exact candidate in the existing bounded
index plus its public metadata and private trusted projection. The same
transaction validates the canonical immutable PNG, current owner generation,
visibility and erasure state, and validates prior target identity. A hidden,
erased, missing, stale or mismatched candidate aborts without any writes. The
apply path can only create/update the exact asset and private binding with
write preconditions; it cannot delete anything or edit the index, metadata,
canonical media, config, Rules, generation, markers or siblings. If the
candidate projection does not exist, stop; do not switch to the broad writer.
A verified active composed Rules release and the separately gated signed
Preview build are still needed for guest access.

## Empty-index bootstrap

If the exact candidate/index projection is absent, the separately reviewed
bootstrap command appends `--bootstrap-expert-fixture` to the above dry-run.
With the same apply authorization and independently reviewed receipt hash,
this mode may create exactly five documents, atomically: the one-ID index,
public metadata, private trusted metadata, exact PNG and private gated binding.
All five must be absent and every write uses `exists:false`. It cannot replace
or clear any current index or any conflicting record. If an operator has
already bootstrapped the same fixture, use the ordinary dry-run for status;
do not try to bootstrap over existing state. The current authenticated owner
and erasure/visibility checks still apply before writing. This mode never sets
any client flags, policy, cloud roles or Rules.

The real canonical `expertV2PublicMedia.publishedAt` must be a Firestore
timestamp equal to the projected timestamp; this is also compared by the guest
Rules. With a separate explicit `--backfill-legacy-expert-published-at` switch
on bootstrap only, a strictly absent field can be repaired from the same
transaction's canonical Firestore server createTime, but only after confirming
the exact unique trusted published job and the private review's owner. An
existing field, updateTime or an operator-supplied timestamp is never changed
or substituted. The one additional update uses a publishedAt-only field mask
and the canonical update-version precondition; it commits with the five
creates or nothing. The independently reviewed opaque ID must correspond to
the attested creation timestamp. Dry-run reports six writes on this path.

## Append existing public synthetic publications

To add another already-public PNG for the same independently approved current
creator generation, use `--append-expert-fixture` instead of bootstrap.
Prepare a separate exact receipt/file hash for each publication. Begin in
dry-run and, only if approved, use the existing explicit apply flags. It
checks the exact unique trusted published job and review in all append cases.
Both already-enrolled slots must share the exact owner and current generation;
the existing versioned index is preserved and re-ordered by canonical upload
time with the addition. It refuses a missing, conflicting or >2-entry index,
or any existing target node; all four new projection paths use create-only
preconditions. No current asset/binding is replaced and no visibility flag
is modified on the source. A separate opt-in attested missing-field repair
uses the same publishedAt-only mask as bootstrap when required. Expect five
planned writes, or six if one exact legacy timestamp needs repair. Do not
treat a failed append as authorization to use the broad materializer.
