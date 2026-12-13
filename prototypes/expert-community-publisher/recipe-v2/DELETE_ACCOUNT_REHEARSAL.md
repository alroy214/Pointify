# Closed-world synthetic Delete Account rehearsal

This is one runnable recipe for the explicitly seeded demo subject, not a live
worker, HTTP route, attestor or complete account model. It accepts only an
exact closed-erasure fixture UID and actual #159 store on loopback
`demo-pointify-erasure`. Only the fixture gives the #187 start handler an
enabled test prerequisite provider, and only a tiny in-memory map simulates
Auth. The real #187 default remains inert.

The positive synthetic scope includes one owned canonical no-image vector,
one authored star on a neighbor's surviving vector (with exact paired rating
adjustment), one versioned owner cloud backup, explicit erasure operation and
fences, and one exact fake Auth generation. #171, #174, and #160 provide the
actual Firestore cleanup; #179 read-only vector verification and #160 backup
verification independently gate the durable #154/#159 transition to AUTH.
The test also checks the exact owner rows are gone, the neighbor's star and
backup survive unchanged, and only the expected rating on their design
changes. #159 replaces completed operation metadata with its bounded receipt;
the erasing markers and minimal receipt intentionally remain.

The closed-world synthetic root census blocks any root outside the fixture
contract, including profile/handle, Expert or unknown quota/legacy roots.
There is **no Expert/private cleanup shortcut**: active or even unattributed
Expert data stops this specific rehearsal, rather than incorrectly reusing
#180's public seal as complete erasure. Unknown vector/backup descendants fail
in their exact adapters. The neighboring fixture is knowingly seeded with
no hidden unrelated schema. This is not proof of live data coverage or a real
provider fence. Do not use a fixture readiness provider outside this demo.

The three tests run only in disposable Firestore emulator 1.19.8:
- Same initiating request, interrupted backup stage, durable retry after a
  reconstructed worker, independent VERIFY, then another reconstruction
  before fake Auth-last with exact generation and completed minimal receipt.
- Unsupported Expert root prevents any cleanup/Auth; durable retries block.
  The guarded intent may already have hidden its own canonical vector.
- A residual backup found in independent VERIFY keeps the durable operation
  out of AUTH and the in-memory account intact.

For the focused local run use exact #159, #160, #171, #174 and #179 (plus their
sibling prerequisites) on PYTHONPATH, loopback demo as in those branches, and
`python -m unittest -v test_delete_account_rehearsal_emulator`. No mounted
functions/router, deployments, Firebase Auth, project upgrades, keys/IAM,
user records, APK or #95 interactions.
