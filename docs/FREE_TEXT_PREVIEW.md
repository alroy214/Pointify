# Preview free-text cursor input

The local alternative turns one description into one editable cursor candidate. A
ready Nano remains the default. The local option does not require Nano, an
account, an extra download, the image model, or the Internet. Basic also keeps the
original Guided controls. Expert keeps the direct sprite prompt; selecting local
input only requests an editable caption for the verified shape/color subset.
No action is taken by a parsed prompt, and a caption does not render until the
user explicitly accepts it and requests generation.

The Preview asset is a reduced task projection of
[sentence-transformers/static-similarity-mrl-multilingual-v1](https://huggingface.co/sentence-transformers/static-similarity-mrl-multilingual-v1/tree/b68f4122911bcffcd6e1f695f2d99cd6788972d8).
The source weights SHA-256 is
`8245ab78ee71dded845a82d2270fcb9e785b29dad0e1619f69d5390c47d9ba00`.
The pack uses an English/Spanish/Hebrew WordPiece vocabulary, a 20-dimensional
projection of the published 1024-dimensional vectors onto cursor-shape anchors,
signed 8-bit vector values with per-token scales, and a bounded reader.
The asset is 1,558,746 bytes before APK packaging, SHA-256
`7f55206b963ff78160ed84204fa180f8671cb52198ec8b5bc4f0c59042552b0f`.
The parser recognizes the available vector shapes and known color, size, outline,
and opacity fields. It can abstain on unsupported, ambiguous, or out-of-range
requests. Expert's separate download and drawing resolution are unchanged.

## Verification

Desktop model selection compared five alternatives on the same synthetic suites.
This model initially matched 37/48 supported descriptions, made one incorrect
proposal, and declined all 30 unsupported descriptions. An explicit geometry
guard corrected the misclassified three-sided shape on that exposed suite. These
are synthetic results, not a claim about general language coverage.

Run the pinned repository static checks and Android test matrix on the same
candidate bytes. On a tablet without Nano, select local free text and verify a
simple cursor description works offline without model setup. Verify a ready Nano
is still the default, explicitly selected local text stays selected separately
per mode, and unsupported input leaves the installed system cursor untouched.
Verify Expert still requires a separate acceptance for caption and raster output,
and that selecting Basic free text does not provision Expert.
