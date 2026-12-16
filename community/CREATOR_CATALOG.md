# Public creator catalog (Preview)

The vector creator route uses the selected design's immutable author ID with
`designs(status == published, ownerUid == author)`, descending by creation time.
Pages are read from the server only with the existing bounded Firestore cursor.
Existing public/verified Preview rules continue to apply; the route grants no
additional Firestore access and does not list owners' draft/hidden records.

`firestore.creator-indexes.json` is an **additive index fragment**, not the full
deployed configuration. A Preview operator should verify the index is present
or merge only this index into the existing Preview indexes and wait for Ready
before enabling a review build for manual acceptance. Do not deploy this fragment
by itself, replace existing indexes, or change Production.

The public Expert v2 recent feed intentionally omits creator identity and
has no creator-filtered cursor; the old media endpoint also has no author query.
This route uses vector designs only. It does not search through generic media
pages or assume that the current cached page is a portfolio.

The standalone change keeps the visible design-detail back action. When the
Studio Community-aware back dispatcher is integrated, the combined build must
route its single visible back control to the underlying detail/gallery instead
of leaving Community.
