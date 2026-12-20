# Shared public creator: trusted enrollment contract (#334)

This is the shared writer and an explicit, not-yet-enabled existing Render guest reader. It is called only
after existing authenticated Expert first-publish or verified Regular first-finalize checks,
and adds two **private** create-only writes to the canonical Firestore transaction
when the corresponding review factory explicitly passes `creator_enrollment=True`. Ordinary host
configuration still does not pass it. The publisher response is unchanged.

Both invoke the same transaction builder with the verified publishing UID and
exact independently reviewed source incarnation. Regular also checks the
same account generation already admitted by its canonical finalizer. Its one private owner/generation slot is checked bidirectionally
against the private opaque alias record. A new Auth generation cannot reuse
the earlier alias; ambiguous/missing rows, alias collisions, both erasure
operation/fence spellings, all three visibility gates and a malformed handle
fail closed. No title, date, UID, server-side cursor key, or private path is
added to a public document. An existing publication retry does not mint an
alias, and this is not a migration of legacy rows.

## Remaining before activation

1. Verify true concurrent Regular/Expert first publication and account erasure
   against the exact composed non-production Rules. Both orderings and a
   retirement between render and commit are covered in offline fixtures. Do
   not permit client access to either private collection.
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


### Guest wire ready for Android review

* `GET /api/expert/v2/creator/<opaqueAlias>/{regular|expert}/{latest|opaquePage}`
  returns `alias,name,kind,cursor,revision,items,next`. The common revision is
  opaque and includes both sections, so readers can reject a mixed snapshot.
  Up to ten rows contain only `id,kind,title,publishedAt,imageSha256`.
* `GET .../<opaqueItem>.png` returns the original verified PNG after checking
  the current exact inventory again. Expired alias, unknown cursor, or
  retired item doesn't disclose owner, hidden flags or a former preview.
* The same read-only transaction verifies enrollment, current public profile,
  account generation, both erasure spellings and current per-item authority.
  Inventory beyond the bounded proved owner scope and unproven eligible
  legacy material refuse rather than silently producing a partial profile.
  Verified undated Expert records carry null; age fences don't rank them.
* Existing Render stages now include the module. Ordinary production factory
  leaves it disabled; an independent reviewed bootstrap must explicitly
  configure the trusted factory, observe a genuine positive enrollment and
  confirm guest denial after hide/erasure before linking Android or Pages.
