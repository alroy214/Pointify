# Joined account-erasure client leaves and public-read regression

This unmounted disposable-emulator extension to #209 does not delete a real account or enable account deletion. The coordinator proves canonical authored blocked-account rows, vector reactions and vector reports clean under the existing lease/generation and fixture writer fence. The bounded name-only census declines unknown paths or larger corpora, reads only owned rows in full and uses exact version preconditions. Other members' authored records are not deleted; an inbound block prevents that inventory showing clean.

## Focused verification

- `test_joined_known_scope_erasure_emulator.py`: 2/2 on Firestore Emulator v1.19.8; authored blocks/reactions/reports are deleted and independently observed absent after restart, while other members' sample rows remain unchanged. Unknown-root fixture remains in FENCE; canonical fixture stays in VERIFY and fake Auth remains present.
- `test_joined_public_erasure_check.py`: one separate disposable integration, using `publication_gateway.py` exact blob `4f998a226523d607d9b6c2a932731d71946e97a4` from #204 commit `7ceb942c5e0a0c44b154b7e8a5349b5e0b046490` on `PYTHONPATH`. Supply that source from a separate checkout (do not mount it or enable a deployment). With the emulator bound to loopback, run the test from recipe-v2. Two independent transports of the shared gateway returned direct-media 200 then 404 and catalog 1 then 0, with no-store. This exercises the shared kernel, not live Vercel/Render ingress or cache. The test restores its own synthetic feed config for the guest observations; the mutation runs with the exact closed #209 root allowlist. The public media/count rows were independently absent and neighbor vector rating fell only for the vote removed.

## Remaining release gates

1. Cover every creator-owned network placement and direct route: regular, Expert, legacy and curated placement. Do not erase app-owned curated files or another member's unrelated content, backups, bookmarks or locally downloaded copies. Missing legacy attribution is a stop, not permission to remove everything.
2. Independently verify both actual Preview origins and any managed caches. Ensure all writers obey an exclusive deletion fence and cannot republish between verification and cleanup.
3. Close canonical owner-quota, inbound reference, legacy and other writer/root coverage without decrementing aggregate-only community quota. An owner quota keyed by SHA-256(uid) is still linkable.
4. Reconcile the owner-linked operation, visibility markers, Expert retirement receipt, seal, pin, milestones and mailbox checkpoint under an approved retention policy. Preserve needed evidence until independently pinned completion and Auth state; a coarse anonymous aggregate cannot substitute for per-owner verification. This fixture still refuses Auth removal.
