
## Public projection transition proof

The dry proof additionally reconciles each targeted publication with its
owner's published job and untouched same-key private review. Its successor
digest commits to the ordered feed after subtracting only the subject's
verified media references, including the no-reference case. The proof checks
the exact current owner count and does not change the feed, count, job, review
or media. The two new synthetic tests exercise multiple surviving entries in
their original order, out-of-feed subject media, duplicate feed entries and
wrong owner count. Five total plan tests pass on the exact #159 demo store.

Two gates block even this demo from planning executable deletes:

1. **Writer quiescence is not established.** The #152 publication transaction
   checks the erasing marker, but `firestore_claim.py` and the worker's
   `pointify_recipe_worker.py::_finish` do not yet consume the same owner
   marker inside their write transactions. The store's erasure-worker lease
   is not a writer-quiescence receipt. A complete fence must cover all enabled
   writers and their in-flight retries, with independent transactional proof.
2. **No atomic retirement receipt.** The #167 coverage invariant intentionally
   treats a published job whose media is missing as incomplete evidence.
   Removing media now and retaining jobs/reviews would leave later verification
   or a run after an ambiguous response unable to distinguish committed
   retirement from pre-existing missing media. A durable typed retirement
   checkpoint must be bound to the lease/generation, exact attribution and
   versions, and written atomically with owner-only public changes. Original
   trusted jobs/reviews must survive until the later cleanup phase. The
   checkpoint also needs its own retention and absence checks.

No Boolean/assertion supplied by a caller substitutes for either gate.
The proof reports both blockers unconditionally and exposes no mutation API.
