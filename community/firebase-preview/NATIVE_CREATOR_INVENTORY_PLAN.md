# Native creator inventory: trusted Preview candidate (#334, #381)

This is a read-only same-transaction planner, layered on #368. It requires
the existing exact split creator alias still enrolled and currently
authorized, current verified public name, same immutable Auth generation,
no erasure fences/operations, and canonical publication ownership. It
uses the exact current Vector slots and the bounded owner-scoped Expert
query with its trusted job/private review join; a different owner's cursor
cannot borrow the alias. Earlier account incarnations and hidden material
are not eligible. Expert visibility is checked separately from Regular.
Malformed, over-bound or unsupported *eligible* media refuses the complete
candidate rather than claiming a partial creator portfolio.

The first planner output is a publishable **candidate**, not a live cache or
authorization decision. It matches the #381 typed source:

* Identity: `{scope:{alias,generation},name}`.
* Section page: `{scope,kind,cursor,ids,next}`; section literals
  `regular` and `expert` can map to the Android enum. Pages have at most ten
  IDs, with null cursors at the head/end as described by #381.
* Exact item: `{scope,entry:{kind,id},title}`, with public labels only.
* The separately returned server-only mapping contains the raw provenance
  for future exact alias/entry lookups. Do not expose, commit, or log it.

IDs are opaque 32 lowercase hex scoped with a stable operator-controlled
32-byte key; no key is included, stored, provisioned, or logged by this
draft. A new Auth generation cannot use the prior item IDs. Pagination
tokens include the section and snapshot, not a raw cursor key. A future
trusted publisher must atomically replace authorized index state and
continue to prove exact live visibility and account generation on every
identity and item read; an old planner result is never reusable authorization.

Current global feeds do not carry these creator-local 32-hex IDs. Both
Regular and Expert routes still need a private trusted mapping from their
selected canonical/public item to this exact scoped entry, plus an approved
Firestore shape, rules, writer and retirement. This PR does not change
existing #353 or #371 paths, add an IAM identity, activate any feature flag,
or wire the user-facing creator link.
