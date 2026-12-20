# Render Expert publish handoff, staged on the deployed source

This overlay is based on `2bbb5466` (the deployed #298 revision), not the configured deploy branch. With no new settings it retains current publication, withdrawal, gallery reads, and named-profile generation enrollment. It does not alter worker routing or provision anything.

The existing Render service can opt in to the reviewed PNG publish receipt only when both its dispatch and Expert publish-broker flags are intentionally enabled and its server-side credential is present. A missing credential leaves dispatch off. The first Firestore transaction persists the requested receipt; the final transaction publishes the image and commits its ready receipt and exact private authority together. GitHub receives only the opaque operation ID at a fixed destination. GIFs, existing publication retries, withdrawal, and live routes for hide or restore are unchanged. No new public HTTP route is added.

Do not enable this overlay until GitHub main can accept and validate this operation, the active Firestore writer and reader can use the exact receipts without unnecessary privileges, and the published gallery is re-read immediately before public output. The wakes are bounded, best effort, and not a durable queue. Retain the current refresh while this path is not independently proven. The live source does not yet consistently honor individual Expert visibility across its existing guest paths, so this overlay does not port that operation.

This overlay does not select or remove a renderer provider or replace #399. It does not implement Regular publication or deletion.
