# Native creator inventory contract (#334)

Status: review only. No Firebase configuration, Rules, transport adapter, guest activation, or entry-point switch. The reusable renderer accepts explicitly supplied Regular and Expert sections, not globally recent items.

- An exact discoverable item must return an opaque creator alias and opaque enrollment generation after the backend proves canonical ownership, live/public visibility, and current account generation. Regular and Expert entry must resolve the same alias+generation.
- The exact identity read exposes only alias, generation and public display name. Exact page reads expose alias generation, section, echoed cursor, a bounded page of opaque item IDs, and next opaque cursor. No public UID, raw source paths, owner joins, or list queries.
- Each item read rechecks exact page alias generation, canonical ownership and per-item/author public state. The public result contains the title and opaque item identity; media needs the existing verified renderer with a matching exact item binding. When clicked, re-read the exact item before opening the selected detail.
- A successful empty page is distinct from an unavailable page. A concealed item must not appear, even when indexed on a stale page. Generation changes invalidate the page rather than allowing it under an old alias. A candidate renderer does not claim complete inventory before pagination is exhausted.
- Existing #353 is bounded Vector-only. #368 is trusted owner-side verification and preparation, not a guest API. #372-style globally paged Images are not author-scoped. Unsupported canonical legacy/GIF data must be surfaced during backend inventory reconciliation, not dropped to claim completeness.
