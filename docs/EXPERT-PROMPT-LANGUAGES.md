# Offline Expert prompt languages

The Expert UI shows whether each word or phrase can be passed to the exact, already bundled sprite vocabulary. The typed text stays unchanged. The input sent to the pixel-art model is a bounded sequence of accepted English tokens; unknown terms are not silently dropped. A recognized word or compact dictionary gloss is not a promise of natural-language translation or of image quality.

Hebrew and Spanish alias packs are separate data files under `app/src/main/assets/pointify-expert-language`. The signed APK loads both locally; it downloads neither the source dictionaries nor any remote language data. New packs can be built independently; this change does not introduce an in-app downloader or machine-translate the app's UI.

## Source and license

The two derived dictionaries use data from contributors to [English Wiktionary](https://en.wiktionary.org/), extracted by [Kaikki/Wiktextract](https://kaikki.org/) and distributed as tabfiles by [Vuizur/Wiktionary-Dictionaries](https://github.com/Vuizur/Wiktionary-Dictionaries/tree/be0cfb8d614470bc8b9d9006ddff8b921cd5c2e3), revision `be0cfb8d614470bc8b9d9006ddff8b921cd5c2e3`. Those data and these adapted packs are distributed under [CC BY-SA 3.0 Unported](https://creativecommons.org/licenses/by-sa/3.0/). Wiktionary entry pages and their histories are available by looking up each source headword on English Wiktionary.

The adaptations strip HTML and definitions, normalize accents for lookup, remove ambiguous imported entries, keep only strings composed of tokens in the shipped vocabulary, and add a small Pointify visual-term overlay. They do not ship the original full dictionary. The app code license is unchanged. The model vocabulary remains a separate pinned third-party asset from AnticPan.

## Regenerate and assess

Acquire the pinned Hebrew-English and Spanish-English TSV from the tabfile repository above and the model's pinned `vocab.json` (see `prototypes/expert-repro/fetch-downloadable-sprite-support.sh`). Run:

```sh
python3 scripts/build-expert-prompt-lexicon.py \
  --vocab vocab.json --hebrew he-source.tsv --spanish es-source.tsv --output packs
gzip -n -9 -f packs/he.tsv packs/es.tsv
```

Initial output contains 2,704 Hebrew entries and 24,322 Spanish entries, 106,244 combined gzip asset bytes. This is not one unique translation per model token; conservative gaps are marked unknown. Verify both shipped file sizes and the generated token sets when changing sources.

## Visual vocabulary expansion

`scripts/expert-visual-core.tsv` is an original, reviewed Pointify overlay for the same two offline language packs. It covers common animals, objects, colors, materials, lighting, and documented model view and shape compounds. Existing aliases keep their prior meanings: the overlay does not override an existing translation or an accepted English input. An overlay target absent from the pinned model is not emitted.

The pinned vocabulary contains 10,944 accepted entries, including 10,943 letter-led single-string word or compound entries and one numeric-leading entry. These are model input tokens, not a bilingual dictionary. The coverage below counts distinct whole targets that can be produced **as one exact model token** from a localized alias. This deliberately excludes English fallthrough and words that occur only as parts of a multi-token gloss (for example, an existing alias that produces `an ocean` is still supported).

| Pack | Localized aliases | Distinct whole targets | Of the first 250 model IDs |
| --- | ---: | ---: | ---: |
| Hebrew | 3,107 (+399) | 811 (+259) | 234 (+169) |
| Spanish | 24,734 (+412) | 1,980 (+255) | 238 (+171) |

The overlay names 313 accepted exact targets: 304 are covered as one token in Hebrew and all 313 in Spanish. Remaining gaps include exact forms with only an existing phrase or ambiguous Wiktionary senses, rare corpus compounds, and English-only terms; unknown input remains marked unknown. A reverse audit across the full pinned source found an exact English gloss witness for 961 Hebrew and 3,303 Spanish whole targets before disambiguation, not enough to claim full safe coverage. Both expanded packs total 112,081 bytes gzip and 590,422 bytes decoded; they are still local and require no runtime network.

## Separate DBnary visual-sense overlay

The DBnary English Ontolex snapshot of 2026-10-01 is a separately attributed source, supplied under CC BY-SA 4.0. Its attribution and exact snapshot link ship in `dbnary-NOTICE.txt`; the primary-source references and gloss fingerprints are kept in `scripts/expert-dbnary-visual-manifest.json`. This does not relicence the original CC BY-SA 3.0 dictionary packs.

The overlay only accepts an exact model noun or adjective with one unambiguous forward English target and one explicit visual gloss (such as an animal, material, object, or color). English input and prior aliases are reserved. The pinned reverse Wiktionary files are used to reject affirmative competing glosses, not to assume uncovered translations are incorrect. A manual keep list then removes unsuitable senses, uncertain mappings and unwanted near-synonyms. No translation is generated on-device or uploaded.

| Added overlay | Approved aliases | New distinct exact targets | Total distinct exact targets |
| --- | ---: | ---: | ---: |
| Hebrew | 128 | 111 | 922 |
| Spanish | 246 | 112 | 2092 |

The curated base and overlay together use 597,076 decoded bytes, below the 2 MB limit. Unknown and ambiguous terms still remain unknown; this is not the entire model vocabulary. Overlay rows cannot replace existing aliases.

Rebuild only from local, digest-pinned inputs:

```sh
python3 scripts/build-expert-dbnary-overlay.py --vocab vocab.json \
  --dbnary en_dbnary_ontolex_2026-10-01.ttl.bz2 \
  --hebrew he-source.tsv --spanish es-source.tsv \
  --base-packs app/src/main/assets/pointify-expert-language \
  --reviewed scripts/expert-dbnary-visual-reviewed.tsv --output dbnary-output
```

The command outputs both TSV assets and their manifest for review. The full upstream RDF dictionary never ships.
