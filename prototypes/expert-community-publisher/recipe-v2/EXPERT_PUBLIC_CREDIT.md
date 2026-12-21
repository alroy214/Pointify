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

Remaining writer prerequisite: the authenticated explicit review must let the
owner opt in to a public title and send it with the exact review digest. The
verified generation/handle must be resolved by the server in the publication
transaction and bound to the same canonical media document, after which the
existing exact projection finalizer can write the companion. Do not put either
title or creator into draft-generation metadata.

Important: the Android canonical /v1/community/expert/publish flow uses
DurableExpertPublisher and writes expertPublications/{uid_slot}/media/current,
whereas the current Preview guest Images asset reader trusts
expertV2PublicMedia/{canonicalHash}. The older /api/expert/v2 publication gateway
cannot prove that it owns the canonical Android path. Before enabling this
companion, wire and verify the authoritative bridge for the exact reviewed
digest and generation. Never assign a title to an unrelated or legacy record.
Current Rules deny this companion; absence and denial retain the original
localized image label and omit creator.
