# Fire-tip motion v1

Pointify #64 source study, not part of the app or either deployment. Existing
Recipe V2 binary and delivery behavior are untouched. No direct user image
uploads, public new-motion recipes or model-pack changes are included.

The proposal only animates the upper tip of an independently recognized
generated warm flame. Frame zero is the exact 18×18 RGBA model output; the actual
requested hotspot is fixed, no global translation, palette shift or template
substitution. The lower/base and pixels outside the selected part remain fixed
except for a displaced tip entering previously transparent space. Six fixed
delays in centiseconds: 11, 8, 10, 12, 8, 10 (590 ms per cycle). Output is raw
RGBA in row-major order, R/G/B/A channel order, without a GIF encoder dependency.
The replay GIF verifier checks exact opaque RGB, binary alpha, and exact delays.

The caller must first recognize a pinned **known supported subject/recipe (exact `fire` or `flame`)** from
the verified model vocabulary. An arbitrary filename, user-supplied flag,
color, image, or prompt substring is insufficient. Typed near matches, blue
fire, imported art, dragon wings and all other subjects are currently not
supported. Even a supported flame can be declined for shape, hotspot, border,
palette, lack of connectivity, pose count or excessive disappearance. In that
case retain the unchanged still image, not a pulse or unrelated template.

The C ABI and six timestamps are the proposed versioned **offline** boundary
shared by Android/server. No client/server integration or remote protocol is
activated here. The replay compiles the same C with Linux GCC and Android NDK
Clang and requires the native Android x86-64 emulator's output bytes to match
the host (including every frame, pixel and delay). It does not establish
physical Samsung/DeX motion quality, Android app integration, arm64 replay,
GIF encoder parity against the existing Android encoder, renderer parity
across devices, or receipt/publication security. Keep public upload off; an
eventual trusted release needs independent cross-target source/model/motion
version binding and confirmation over the exact server-created image.

## Source evidence

Five checks are distinguished: the fresh real-model samples, visual tip/base
review, binary RGBA/timing determinism, GIF round-trip, and Android/Linux native
ABI replay. Fresh held-out seeds 13, 31, 66, 109, 435, 701, 2027 and 9001
yielded 8/8 for exact `fire` and 8/8 for exact `flame`. The exploratory
`red fire` geometry gate accepted only 1/8, so it stays disabled; blue also
stays disabled. All 24 fresh non-fire controls declined including when the
geometry gate was deliberately supplied the fire subject. No claim of
non-English labels, modifiers, or polygon/wing part recognition.

Fixtures are only synthesized test prompts from the pinned Pointify native
model, not user data. Initial lineage: public test-only [calibration][initial],
[prior held-out][old] and [new held-out][new] Actions runs. Each fixture carries
the original PNG SHA-256. The fixture report records accepted/declined entries,
checked changed pixel counts and hashes of derived timelines/GIFs.

[initial]: https://github.com/alroy214/Pointify/actions/runs/49068547446
[old]: https://github.com/alroy214/Pointify/actions/runs/49068744525
[new]: https://github.com/alroy214/Pointify/actions/runs/49070612211
