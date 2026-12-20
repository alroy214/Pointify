# Shared public creator: trusted enrollment contract (#334)

This is the first writer, not an Android or public endpoint. It is called only
after the existing authenticated hosted Expert first-publication checks and
adds two **private** create-only writes to that same Firestore transaction when
the review host explicitly passes `creator_enrollment=True`. Ordinary host
configuration still does not pass it. The publisher response is unchanged.

Both Regular and Expert must later invoke the same transaction builder with
the verified publishing UID and exact independently reviewed source
incarnation. Its one private owner/generation slot is checked bidirectionally
against the private opaque alias record. A new Auth generation cannot reuse
the earlier alias; ambiguous/missing rows, alias collisions, both erasure
operation/fence spellings, all three visibility gates and a malformed handle
fail closed. No title, date, UID, server-side cursor key, or private path is
added to a public document. An existing publication retry does not mint an
alias, and this is not a migration of legacy rows.

## Remaining before activation

1. Wire the existing verified Regular first-publish transaction to the same
   builder, and test concurrent Regular/Expert first publication and account
   erasure against exact composed Preview Rules. Do not permit client access to
   either private collection.
2. The guest route must run a fresh read-only authoritative transaction that
   resolves the alias, joins the complete exact Regular and Expert inventory
   of that same current owner/generation, and proves current canonical media
   and per-item visibility before emitting the safe name, paged public items
   or links. No route should serialize the returned private object or export
   a card when no currently eligible items remain. Unknown publication dates
   stay null and must not be replaced by Firestore creation/update time.
3. Separately approve enrollment/migration for existing creators. Where
   generation or trusted ownership is missing, do not infer one from GitHub
   captions or guess the UID. Deleting old private enrollment records belongs
   in the native erasure inventory before enabling new writes. Old aliases
   never regain public access after an account generation change.

No new hosting, credentials, guest Rules grants, release paths, or deployment
are part of this patch.
