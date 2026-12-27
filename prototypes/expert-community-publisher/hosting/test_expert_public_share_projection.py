"""Offline contract tests; synthetic fixtures never establish public visibility."""
from copy import deepcopy
from dataclasses import replace
from hashlib import sha256
import unittest

from expert_public_share_projection import (
    ORIGIN, ROUTE, ReleaseReadback, SourceWitness, resolve_share_link, verify_writer_receipt,
)
from firebase_gallery_catalog import Unavailable
from firebase_gallery_projection import token


PUBLISHED = "2026-01-01T00:00:00.000000000Z"
VERSION = "2026-01-01T00:00:01.000000000Z"


def digest(value):
    return sha256(value).hexdigest()


def fixture(publication_id="a" * 64, published=PUBLISHED):
    png = b"synthetic canonical source PNG"
    profile = b"synthetic canonical portable profile"
    source = SourceWitness(publication_id, digest(png), VERSION, published, True, png, profile, png)
    opaque = token("expert", publication_id, published) if published is not None else digest(
        ("pointify-undated-expert-v1\n" + publication_id).encode("ascii"))
    stem = "cursor-" + digest((opaque + digest(png) + digest(profile)).encode("ascii"))
    row = {"kind": "expert", "stem": stem, "caption": "Expert", "publishedAt": published}
    detail = ("# Expert\n\nType: Expert\n\n" + stem).encode("ascii")
    assets = [
        {"id": 101, "name": stem + ".png", "sha256": digest(png), "size": len(png)},
        {"id": 102, "name": stem + ".pointify", "sha256": digest(profile), "size": len(profile)},
    ]
    readback = ReleaseReadback(100, {"schema": 1, "release": 100, "assets": assets},
                               101, png, 102, profile, detail)
    receipt = verify_writer_receipt(source, readback, exact_writer_row=row,
                                    exact_rendered_detail=detail)
    return source, readback, row, receipt


class ExpertShareProjectionTest(unittest.TestCase):
    def setUp(self):
        self.source, self.readback, self.row, self.receipt = fixture()

    def resolve(self, *, source=None, readback=None, receipts=None, **kwargs):
        return resolve_share_link(self.source.publication_id, self.source.digest,
                                  self.source if source is None else source,
                                  self.readback if readback is None else readback,
                                  (self.receipt,) if receipts is None else receipts, **kwargs)

    def test_disabled_and_exact_revocable_link(self):
        self.assertIsNone(self.resolve())
        self.assertIsNone(self.resolve(enabled=1))
        link = self.resolve(enabled=True)
        self.assertEqual(link, f"{ORIGIN}{ROUTE}/{self.source.publication_id}/"
                               f"{self.source.digest}/{self.receipt.key()}")
        self.assertEqual(link, self.resolve(enabled=True, expected_key=self.receipt.key()))
        self.assertIsNone(self.resolve(enabled=True, expected_key="f" * 64))
        self.assertNotIn("github.com", link)
        self.assertNotIn(self.receipt.stem, link)

    def test_no_historical_guess_or_duplicate_receipts(self):
        self.assertIsNone(self.resolve(enabled=True, receipts=()))
        self.assertIsNone(self.resolve(enabled=True, receipts=(self.receipt, self.receipt)))
        other_source, other_readback, _, other_receipt = fixture("b" * 64)
        self.assertEqual(other_source.digest, self.source.digest)
        self.assertNotEqual(other_receipt.stem, self.receipt.stem)
        self.assertIsNone(self.resolve(enabled=True, source=other_source,
                                       readback=other_readback, receipts=(other_receipt,)))
        self.assertIsNone(self.resolve(enabled=True, receipts=(other_receipt,)))

    def test_hidden_stale_guest_or_modified_source(self):
        for source in (replace(self.source, visible=False),
                       replace(self.source, visible=1),
                       replace(self.source, version="2026-01-01T00:00:02.000000000Z"),
                       replace(self.source, published_at="2026-01-01T00:00:01.000000000Z"),
                       replace(self.source, guest_png=b"not current"),
                       replace(self.source, profile=b"changed canonical"),
                       replace(self.source, digest="0" * 64)):
            with self.subTest(source=source):
                self.assertIsNone(self.resolve(source=source, enabled=True))

    def test_undated_source_needs_same_current_witness_and_ledger(self):
        source, readback, _, receipt = fixture(published=None)
        self.assertIsNotNone(resolve_share_link(source.publication_id, source.digest, source,
                                                readback, (receipt,), enabled=True))
        self.assertIsNone(resolve_share_link(source.publication_id, source.digest,
                                             replace(source, guest_png=b"missing"),
                                             readback, (receipt,), enabled=True))
        self.assertIsNone(resolve_share_link(source.publication_id, source.digest, source,
                                             replace(readback, ledger={"schema": 1, "release": 100,
                                                                       "assets": []}),
                                             (receipt,), enabled=True))

    def test_readback_asset_and_detail_mismatch(self):
        for readback in (replace(self.readback, png_id=103), replace(self.readback, profile_id=103),
                         replace(self.readback, release_id=101), replace(self.readback, png=b"bad"),
                         replace(self.readback, profile=b"bad"),
                         replace(self.readback, detail=b"stale public page")):
            with self.subTest(readback=readback):
                self.assertIsNone(self.resolve(readback=readback, enabled=True))
        for mutation in (lambda ledger: ledger["assets"].pop(),
                         lambda ledger: ledger["assets"].append(copy_row(ledger)),
                         lambda ledger: ledger["assets"][0].update(id=102),
                         lambda ledger: ledger["assets"][0].update(sha256="f" * 64),
                         lambda ledger: ledger["assets"][0].update(size=True),
                         lambda ledger: ledger.update(schema=True),
                         lambda ledger: ledger.update(extra="unexpected")):
            ledger = deepcopy(self.readback.ledger)
            mutation(ledger)
            self.assertIsNone(self.resolve(readback=replace(self.readback, ledger=ledger), enabled=True))

    def test_writer_cannot_issue_before_exact_row_and_page_readback(self):
        for row, detail in ((dict(self.row, stem="cursor-" + "f" * 64), self.readback.detail),
                            (dict(self.row, kind="vector"), self.readback.detail),
                            (self.row, b"not the rendered detail")):
            with self.assertRaises(Unavailable):
                verify_writer_receipt(self.source, self.readback, exact_writer_row=row,
                                      exact_rendered_detail=detail)


def copy_row(ledger):
    return dict(ledger["assets"][0])


if __name__ == "__main__":
    unittest.main()
