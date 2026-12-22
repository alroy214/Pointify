# Preview Expert artwork credit (review only)

The additive companion document is keyed by the exact existing opaque gallery ID.
Its canonical publication ID and PNG SHA-256 must equal the already verified
asset. Its public fields contain only schema, publicationId, sha256, title and
creator. The existing asset schema, guest permissions, and all legacy media
remain untouched.

The new get-only Rules reuse the existing current account and visibility fences
and require strict agreement with the server-owned canonical media document
(publicArtworkTitle, publicCreatorHandle, publicCreditGeneration). The two
existing binding/media reads plus the eight existing account checks stay within
the per-request limit. No one can add credits through the client. No names are
inferred from neighboring artwork, private draft names, or legacy samples.

The Preview Expert recipe queue explicitly offers a public artwork title at
review confirmation. The exact existing /api/expert/v2/jobs/{job}/publish
transaction writes that title, the current enrolled public handle, and its
generation on the same canonical expertV2PublicMedia image record. This is the
source the guest asset rules already prove; the independent
/v1/community/expert/publish durable publisher is NOT this gallery source.
Title-less clients remain compatible, and existing art is never renamed.
The projection transaction writes the companion only alongside an existing
exact original PNG asset and private binding, never synthesizing either.
The existing required always-on asset/page materializer remains to be wired
and demonstrated for new queue publications; these patches alone do not
activate or verify the end-to-end live gallery update.

The bundled Preview detail also shows the verified public creator and optional
explicit canonical `publicArtworkDescription`, never a private or fallback
description. The optional schema-2 companion holds that exact bounded string;
schema 1 remains readable without a description. No public list, owner UID,
or new permission is introduced. The canonical producer must explicitly set
this reviewed field; there is no backfill, inferred GitHub metadata, rename,
or description on existing records with no source field. Expert "My designs"
needs a separately verified, paginated owner-bound endpoint across canonical
durable records and the public gallery index. Public author handles do not
satisfy that ownership contract.
