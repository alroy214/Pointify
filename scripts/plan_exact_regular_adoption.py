"""Pure, default-off review of one already-present Regular pair. No writer or transport.

Only trusted protected adapters may supply observations (one current source receipt with
canonical payload bytes, immutable public release downloads by ID, and a complete
current-main managed-document inventory). A read-only classification artifact is NOT
a receipt. No metadata/title/owner association may be inferred from this planner.
The historical unlisted exception is the single reviewed #32 legacy tuple only;
this file does NOT change the existing renderer policy or mount an adoption route.
"""
from copy import deepcopy
from dataclasses import dataclass
from hashlib import sha256
import re

from review_missing_public_pairs import (
    ALIAS, COMMIT, HEX, STEM, REGULAR_KINDS, MAX_FILE, _inventory, _match, _int, _shape,
    ReconciliationUnavailable,
)

LIBRARY = "docs/community-cursor-library"
ORIGIN = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"
OLD_ALIAS = "ad0ba6aab6c0b3c0ce02e5294a93dab8"
OLD_ID = "fc6c87a5256ad7918494569979fbe6ff"
OLD_STEM = "cursor-ce98afabef95e5a864d82e043b95a9ad9c91e3246dbaa80f5035eb9a91d5344d"
OLD_PNG = "0311e86a67184a492584aecaee0474ed5e9fe2bdc5d826d4d1983de1c20f6b2e"
OLD_PROFILE = "166f521e6268eae1066ab4c41ab235f4637ec22ef24bc9efdb688ad996df25de"
OLD_IDS = (912361314, 912361397)
OLD_RELEASE = 490363172
CREATOR_PAGE = re.compile(re.escape(LIBRARY) + r"/creators/[a-z][a-z0-9_]{2,63}/README[.]md")
DETAIL = re.compile(re.escape(LIBRARY) + r"/cursors/(cursor-[0-9a-f]{64})[.]md")
MAX_DOCUMENTS = 200


def _need(condition):
    if not condition:
        raise ReconciliationUnavailable()


def _digest(data):
    _need(type(data) is bytes and 1 <= len(data) <= MAX_FILE)
    return sha256(data).hexdigest(), len(data)


def _placeholder(stem):
    image, profile = ORIGIN + stem + ".png", ORIGIN + stem + ".pointify"
    return "\n\n".join(("# Vector", "Type: Regular", "Sample cursor",
        f'<a href="{image}"><img src="{image}" alt="Vector cursor" width="260"></a>',
        f"[**Download image**]({image}) · [**Download cursor profile**]({profile})",
        "[Back to the cursor library](../README.md)")) + "\n"


def _historical(row, ids, release):
    return (row["type"], row["creatorAlias"], row["publicId"], row["stem"], row["pngSha256"],
            row["profileSha256"], ids, release) == (
            "legacy-regular", OLD_ALIAS, OLD_ID, OLD_STEM, OLD_PNG, OLD_PROFILE, OLD_IDS, OLD_RELEASE)


def _source(observation, expected):
    _shape(observation, ("row", "png", "profile"))
    row = observation["row"]
    _shape(row, ("type", "creatorAlias", "publicId", "revision", "status", "stem",
                 "pngSha256", "profileSha256", "pngSize", "profileSize"))
    _need(row == expected and row["type"] in REGULAR_KINDS and row["status"] == "verified"
          and _match(row["creatorAlias"], ALIAS) and _match(row["publicId"], ALIAS)
          and _match(row["revision"], HEX) and _match(row["stem"], STEM))
    for key, label in (("png", "png"), ("profile", "profile")):
        _need(_match(row[label + "Sha256"], HEX) and _int(row[label + "Size"], MAX_FILE)
              and _digest(observation[key]) == (row[label + "Sha256"], row[label + "Size"]))
    return observation


def _baseline(value, main, release, expected, ids, *, lift):
    _shape(value, ("inventory", "documents", "completeManagedDocuments", "unlisted", "typedIndexAbsent"))
    data, documents, unlisted = value["inventory"], value["documents"], value["unlisted"]
    _need(value["completeManagedDocuments"] is True and value["typedIndexAbsent"] is True
          and type(unlisted) is frozenset and all(_match(stem, STEM) for stem in unlisted)
          and type(documents) is dict and 2 <= len(documents) <= MAX_DOCUMENTS)
    assets, ledger, browsed, details, exact = _inventory(data)
    _need(data["main"] == main and data["releaseId"] == release)
    stem = expected["stem"]
    _need(stem not in browsed and len(set(ids)) == 2)
    names = stem + ".png", stem + ".pointify"
    for i, label in enumerate(("png", "profile")):
        _need(names[i] not in ledger and assets.get(names[i]) == (
            ids[i], expected[label + "Sha256"], expected[label + "Size"]))
    historical = _historical(expected, ids, release)
    _need((stem in unlisted and lift is True and historical) or (stem not in unlisted and lift is False))
    # No producer or caller may declare other historical unlisted rows liftable.
    _need(stem != OLD_STEM or historical)
    detail_path = f"{LIBRARY}/cursors/{stem}.md"
    actual_detail_stems = set()
    _need("README.md" in documents and f"{LIBRARY}/README.md" in documents)
    for path, body in documents.items():
        _need(type(path) is str and type(body) is str and 0 < len(body.encode("utf-8")) <= 200_000
              and body.endswith("\n"))
        match = DETAIL.fullmatch(path)
        _need(path in ("README.md", f"{LIBRARY}/README.md") or match is not None or CREATOR_PAGE.fullmatch(path))
        if match:
            actual_detail_stems.add(match[1])
        if path == detail_path:
            # Existing exact historical placeholder only. No overwrite of third-party or authored metadata.
            _need(historical and lift is True and body == _placeholder(stem) and stem in exact)
        else:
            _need(stem not in body)
    _need(actual_detail_stems == details and ((detail_path in documents) == (stem in details)))
    # For the historical policy lift, the old placeholder is part of the exact reviewed baseline.
    _need(not historical or (lift is True and detail_path in documents))
    return value


@dataclass(frozen=True, repr=False)
class AdoptionReview:
    main: str
    release_id: int
    source_revision: str
    creator_alias: str
    public_id: str
    stem: str
    exact_assets: tuple
    detail_mode: str
    lift_exact_historical: bool
    branch: str
    uploads: tuple = ()
    authorizes_writes: bool = False


def plan_adopt_only(*, expected_main, release_id, expected, asset_ids, read_source,
                    read_baseline, read_public_asset, enabled=False, lift_exact_historical=False):
    """No network, staging, upload, deletion, owner mutation or policy change.

    expected is a separately reviewed exact current singleton verified row.
    read_source must revalidate current owner/generation/visibility/erasure and
    return the genuine canonical bytes. read_public_asset uses the fixed public
    release ID, exact asset ID and canonical name, verifies download origin and
    digest independently; this function compares full bytes, digest and size.
    read_baseline must list all managed details, index, root README, and every
    creator page, immutable exact main/release/all asset/ledger evidence and
    current unlisted policy. A typed event ledger requires its own contract.
    The result is only a normal protected candidate review intent: before any
    future rendering, prove actual source-authorized system title and creator
    route; preserve all unrelated documents and old asset identities; verify
    exact candidate diff and current proof again under fresh CAS. Never merge
    or write from this result itself. No implicit unlisted suppression removal.
    """
    _need(enabled is True and _match(expected_main, COMMIT) and _int(release_id, 2**63-1)
          and type(asset_ids) is tuple and len(asset_ids) == 2
          and all(_int(i, 2**63-1) for i in asset_ids) and type(lift_exact_historical) is bool)
    expected = deepcopy(expected)
    first = deepcopy(_source(read_source(), expected))
    baseline = deepcopy(_baseline(read_baseline(), expected_main, release_id, expected, asset_ids,
                                  lift=lift_exact_historical))
    stem = expected["stem"]
    def compare_public():
        for i, (label, suffix) in enumerate((("png", ".png"), ("profile", ".pointify"))):
            data = read_public_asset(release_id, asset_ids[i], stem + suffix)
            _need(_digest(data) == (expected[label + "Sha256"], expected[label + "Size"])
                  and data == first[label])
    compare_public()
    _need(_source(read_source(), expected) == first)
    _need(_baseline(read_baseline(), expected_main, release_id, expected, asset_ids,
                    lift=lift_exact_historical) == baseline)
    compare_public()
    _need(_source(read_source(), expected) == first and _baseline(read_baseline(), expected_main,
          release_id, expected, asset_ids, lift=lift_exact_historical) == baseline)
    return AdoptionReview(expected_main, release_id, expected["revision"], expected["creatorAlias"],
           expected["publicId"], stem, tuple((asset_ids[i], expected[label+"Sha256"], expected[label+"Size"])
                  for i, label in enumerate(("png", "profile"))),
           "review-placeholder-replacement" if f"{LIBRARY}/cursors/{stem}.md" in baseline["documents"] else "new-detail-review",
           lift_exact_historical, "automation/community-adopt-" + expected_main + "-" + stem)


# Executable synthetic tests: no HTTP, account, file mutation, or asset upload.
def _self_tests():
    import unittest
    from unittest.mock import Mock

    class Tests(unittest.TestCase):
        def setUp(self):
            self.main = "a" * 40
            self.stem = "cursor-" + "b" * 64
            self.ids = (11, 12)
            self.png, self.profile = b"synthetic raster", b"synthetic profile"
            self.row = {"type":"legacy-regular", "creatorAlias":"c"*32, "publicId":"d"*32,
                        "revision":"e"*64, "status":"verified", "stem":self.stem,
                        "pngSha256":_digest(self.png)[0], "pngSize":len(self.png),
                        "profileSha256":_digest(self.profile)[0], "profileSize":len(self.profile)}
            self.source = {"row":self.row, "png":self.png, "profile":self.profile}
            names = (self.stem + ".png", self.stem + ".pointify")
            self.base = {"inventory":{"complete":True, "main":self.main,
                "releaseTag":"community-cursor-library", "releaseId":17,
                "assets":[{"name":name, "id":ident, "sha256":_digest(data)[0], "size":len(data)}
                           for name, ident, data in zip(names, self.ids, (self.png, self.profile))],
                "ledger":[], "browsed":[], "details":[], "detailPairs":[]},
                "documents":{"README.md":"# Project\n", f"{LIBRARY}/README.md":"# Gallery\n"},
                "completeManagedDocuments":True, "unlisted":frozenset(), "typedIndexAbsent":True}
            self.read_source = Mock(return_value=self.source)
            self.read_base = Mock(return_value=self.base)
            self.read_public = Mock(side_effect=lambda release, ident, name: (self.png if ident == 11 else self.profile))

        def plan(self, **overrides):
            args = dict(expected_main=self.main, release_id=17, expected=self.row, asset_ids=self.ids,
                        read_source=self.read_source, read_baseline=self.read_base,
                        read_public_asset=self.read_public, enabled=True)
            return plan_adopt_only(**(args | overrides))

        def test_review_only_exact_new_detail(self):
            plan = self.plan()
            self.assertEqual(plan.uploads, ())
            self.assertFalse(plan.authorizes_writes)
            self.assertEqual(plan.detail_mode, "new-detail-review")
            self.assertEqual(self.read_public.call_count, 4)
            self.assertEqual(self.read_source.call_count, 3)
            self.assertEqual(self.read_base.call_count, 3)

        def test_dormant_no_reads(self):
            with self.assertRaises(ReconciliationUnavailable): self.plan(enabled=False)
            self.read_source.assert_not_called()

        def test_wrong_public_bytes(self):
            self.read_public.return_value = b"unmatched"
            self.read_public.side_effect = None
            with self.assertRaises(ReconciliationUnavailable): self.plan()

        def test_wrong_asset_ids_and_incomplete_baseline(self):
            with self.assertRaises(ReconciliationUnavailable): self.plan(asset_ids=(11, 13))
            self.base["completeManagedDocuments"] = False
            with self.assertRaises(ReconciliationUnavailable): self.plan()

        def test_ledger_conflict(self):
            self.base["inventory"]["ledger"] = self.base["inventory"]["assets"][:]
            with self.assertRaises(ReconciliationUnavailable): self.plan()

        def test_root_or_creator_reference_conflict(self):
            for path in ("README.md", f"{LIBRARY}/creators/fixture_owner/README.md"):
                with self.subTest(path=path):
                    previous = deepcopy(self.base["documents"])
                    self.base["documents"][path] = self.stem + "\n"
                    with self.assertRaises(ReconciliationUnavailable): self.plan()
                    self.base["documents"] = previous

        def test_unlisted_is_not_a_generic_exception(self):
            self.base["unlisted"] = frozenset((self.stem,))
            with self.assertRaises(ReconciliationUnavailable): self.plan()
            with self.assertRaises(ReconciliationUnavailable): self.plan(lift_exact_historical=True)

        def test_existing_unreviewed_detail_never_overwritten(self):
            self.base["inventory"]["details"] = [self.stem]
            self.base["inventory"]["detailPairs"] = [self.stem]
            self.base["documents"][f"{LIBRARY}/cursors/{self.stem}.md"] = _placeholder(self.stem)
            with self.assertRaises(ReconciliationUnavailable): self.plan()

        def test_typed_index_and_main_drift(self):
            self.base["typedIndexAbsent"] = False
            with self.assertRaises(ReconciliationUnavailable): self.plan()
            self.base["typedIndexAbsent"] = True
            changed = deepcopy(self.base); changed["inventory"]["main"] = "b"*40
            self.read_base.side_effect = [self.base, changed]
            with self.assertRaises(ReconciliationUnavailable): self.plan()

        def test_source_fence_changed(self):
            changed = deepcopy(self.source); changed["row"]["revision"] = "f"*64
            self.read_source.side_effect = [self.source, changed]
            with self.assertRaises(ReconciliationUnavailable): self.plan()

        def test_exact_historical_placeholder_baseline_but_not_write_authority(self):
            # Never fabricate the actual payload. This tests only reviewed public metadata, not a source receipt.
            expected = self.row | {"creatorAlias":OLD_ALIAS, "publicId":OLD_ID, "stem":OLD_STEM,
                                    "pngSha256":OLD_PNG, "profileSha256":OLD_PROFILE}
            base = deepcopy(self.base)
            base["inventory"]["releaseId"] = OLD_RELEASE
            base["inventory"]["assets"] = [dict(r, name=OLD_STEM + suffix, id=ident, sha256=sha)
                  for r, suffix, ident, sha in zip(base["inventory"]["assets"], (".png", ".pointify"), OLD_IDS, (OLD_PNG, OLD_PROFILE))]
            base["inventory"]["details"] = [OLD_STEM]; base["inventory"]["detailPairs"] = [OLD_STEM]
            base["unlisted"] = frozenset((OLD_STEM,)); path = f"{LIBRARY}/cursors/{OLD_STEM}.md"
            base["documents"][path] = _placeholder(OLD_STEM)
            self.assertEqual(_baseline(base, self.main, OLD_RELEASE, expected, OLD_IDS, lift=True), base)
            with self.assertRaises(ReconciliationUnavailable): _baseline(base, self.main, OLD_RELEASE, expected, OLD_IDS, lift=False)
            with self.assertRaises(ReconciliationUnavailable): _baseline(base, self.main, OLD_RELEASE, expected | {"publicId":"f"*32}, OLD_IDS, lift=True)
            base["documents"][path] = base["documents"][path].replace("Sample cursor", "Different creator")
            with self.assertRaises(ReconciliationUnavailable): _baseline(base, self.main, OLD_RELEASE, expected, OLD_IDS, lift=True)

    suite = unittest.defaultTestLoader.loadTestsFromTestCase(Tests)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if not result.wasSuccessful() or result.testsRun != 11:
        raise SystemExit(1)


if __name__ == "__main__":
    _self_tests()
