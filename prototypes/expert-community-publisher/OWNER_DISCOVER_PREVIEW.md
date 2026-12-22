# Verified owner Discover contract (draft)
 
The mixed list intentionally remains hidden from every shipped build unless
the Preview build asset explicitly opts into `enableOwnerExpertCatalog` and its
canonical durable publication origin is the approved Preview host. The
application consumes both exact-owner sources and never substitutes a
Regular-only list during a missing Expert route or backend failure.

The new `POST /v1/community/expert/my-catalog` WSGI operation must be mounted on
the same trusted, authenticated service as the durable Expert publish operation.
The service is responsible for Firebase ID-token and revocation verification.
Do not enable the Preview asset before verifying this path against the matching
Firestore project and approved origin. Exercise one Regular and one durable
Expert publication, owner-only paging, account switch, hidden individual post,
hidden account, and native erasure before offering a build.

The separate `expertV2PublicMedia` guest gallery and its #615/#633 public
title/creator metadata overlays are not an ownership source. This read-only
draft covers durable records atomically created by `DurableExpertPublisher`;
it does not assume that any existing upload or Dragon was projected or
published through that writer. To show older queue uploads in the same filter,
first establish an authoritative owner/publication bridge with a dedicated
privacy and erasure review. Never infer such an association from display names.
