# Owner mailbox and private receipt erasure join (disposable only)

One resumable scoped step on #197/#196, with #159 exact leases and #181's
independent read-only observer in its lifecycle test. Never mount this code
or use it for an actual user. Only the existing strictly loopback synthetic
fixture and exclusive fake writer premise are allowed. Child collection
enumeration does not participate in Firestore's transaction, hence the
exclusive writer premise is mandatory and is not live evidence.

1. After the #196 pending checkpoint, before public/private removal, census
   only `expertRecipeRequests/{verifiedUid}/slots` (max 10 canonical keys).
   Verify exact ownership, current version, original timestamp and bounded
   recipe schema. Reject unknown siblings, parent payloads, and descendants.
   Record a digest over slot identities and versions, tied to the same
   operation and pending checkpoint. No recipe bytes, plain UID, bearer,
   content or Auth state enter the new checkpoint.
2. After #197's exact pair has been removed and its original evidence is
   replayable, recheck its receipt version after the #197 re-observation. The
   original canonical publication must link to a checkpointed slot. In one
   transaction delete only the owner's exact slot versions and the #197
   private-cleanup receipt; replace the pending checkpoint with a minimal
   versioned completion milestone. Unknown rows/changed versions fail closed.
3. A renewed worker can replay without mutation. A separate read-only VERIFY
   observes the slot and private-cleanup receipt absence; the joined test
   also runs the existing #181 exact vector/backup/public view and requires
   no private pair finding. Neighbor mailbox and fake Auth remain untouched.

This does not collapse or delete #181's still-required public retirement
receipt/seal/pin ancestry; the test requires and explicitly reports retained
public retirement receipt. There is no new global closure claim for #190/#193
composition, legacy/curated Expert, provider-owned quota/logs, other mounts,
persistent live write fences, final bounded receipt retention or real Auth.
`test_expert_slot_cleanup_emulator.py` has two isolated tests and rejects
running a skipped or partially executed suite.
