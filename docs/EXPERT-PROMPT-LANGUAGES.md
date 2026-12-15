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
