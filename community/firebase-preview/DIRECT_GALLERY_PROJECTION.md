# Direct Firebase gallery projector (Preview)
 
The checkout exposes a trusted server-side function, not a public writer:
 
```python
project_current_preview_gallery(db, cutoff=trusted_utc_timestamp, apply=False)
```
 
The Firestore transaction reads the two canonical publication catalogs, resolves
Expert ownership only through the trusted publication job and private review,
and checks account visibility and erasure in the same snapshot. The candidate
index and public metadata never contain owner identifiers. The function does
not upload, deploy, enable a schedule, or publish download links.
 
Local tests, from the repository root:
 
```sh
PYTHONPATH=scripts:prototypes/expert-community-publisher:prototypes/expert-community-publisher/recipe-v2 \
  python3 -m unittest discover -s scripts -p 'test_firebase_gallery*.py' -v
```
 
The exact transaction was also tested on a fresh, loopback-only Firestore
emulator with synthetic publications for both source catalogs. It selected
both in publication order, did not write on a dry run, kept private ownership
out of public metadata, and retired the Expert projection after an erasure
marker appeared. This does not verify production indexes or media delivery.
 
Before enabling the hourly README publisher: deploy the reviewed Preview
indexes and direct GET rules, verify anonymous entry rechecks and the actual
download/preview transport after hiding and erasing disposable fixtures, and
run the projector using a reviewed, restricted Preview writer. Do not substitute
durable signed asset links for that visibility check. If the transaction
cannot attest a complete bounded source read it leaves the last valid
projection unchanged. Existing static README examples are independent.

### One-off Preview materialization

The CLI reuses the Datastore-scoped ADC supplier already used by the Preview
transport. It does not configure credentials, change public rules, publish the
README, or alter schedules. Use it only with an already approved restricted
Preview identity, not the read-only GitHub staging credential. Put
`scripts`, `prototypes/expert-community-publisher`, its `hosting` directory,
and its `recipe-v2` directory on `PYTHONPATH`, and install the already-pinned
Google Auth and requests dependencies from the Preview transport bundle.

Specify `--project pointify-community-preview`, and set
`GOOGLE_CLOUD_PROJECT=pointify-community-preview`. It is read-only unless both
`--apply` and `POINTIFY_PREVIEW_GALLERY_WRITE_ENABLED=1` are supplied. It prints
only aggregate counts. No workflow calls it by default.

Apply reads back the full retained window in the same transaction. Legacy
bindings are rewritten explicitly, retired IDs are removed together, and an
identical projection commits **zero writes**. Incomplete observations never
masquerade as missing documents.
