# Expert-generated Community media pilot (issues 26 and 64)

The client contribution does not provision or activate a server. An optional
client build flag requests reads only; exact selected payload validation is
still enforced locally. There is no direct Android create/update of
`designs/{id}/expertMedia/current`, no Firebase client credentials in this
patch, and no backend publication when a trusted gateway is unavailable.

- Expert can stage one still and one GIF from the in-memory generated object.
  Imported PNG/GIF and portable saved profiles cannot enter the staged list.
  This is a first-party app UX boundary, **not** source attestation against a
  modified client. Android does not ship a device secret or server capability.
- The still and GIF are rendered through Pointify's default preview cursor
  canvas, not a separate image size. The GIF retains its source frame count,
  source cycle duration and anchor separately; identical-frame coalescing in
  native playback does not rewrite the source timing. GIF alpha is binary by
  file format. No prompt or profile name is passed to a publication gateway.
- The existing Community form reviews the exact bytes, category and explicit
  consent. Ambiguous writes are not retried automatically. Any trusted
  publishing gateway must verify identity, revision, consent and output
  validation independently before atomic publication. It is not provided here.
- The new optional image-read path preserves the legacy PNG route and fallback
  vector view for missing or denied media. A received media envelope is checked
  against its exact digest, pointer hotspot, canvas and decoded bytes. Existing
  clients continue to see the unchanged vector parent. Animated preview keeps
  the full clip; a favorites format that cannot store animation rejects it
  rather than silently saving a still image.
- Do not enable media sharing, launch a gateway, or declare a successful
  publishing round-trip without review and explicit pilot authorization.
