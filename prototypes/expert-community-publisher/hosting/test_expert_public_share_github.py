"""Offline anonymous Main/release proof tests; no GitHub request or real assets."""
from copy import deepcopy
from hashlib import sha1
import json
import unittest
from unittest.mock import Mock

import expert_public_share_github as github
from expert_public_share_projection import (
    LIBRARY_RELEASE, ReleaseMetadataReadback, resolve_share_link, verify_writer_receipt,
)
from expert_public_share_source import prove_current_share_link
from test_expert_public_share_projection import fixture

HEAD = "a" * 40


def blob(text):
    raw = text.encode("utf-8")
    return sha1(b"blob " + str(len(raw)).encode("ascii") + b"\x00" + raw).hexdigest(), text


class AnonymousReader:
    _historical_contents = False
    _historical_allowed = False
    _ordinary_contents = False
    _actions_token = None

    def __init__(self, source, readback, row):
        self.stem = row["stem"]
        target = f"cursors/{self.stem}.md"
        self.index = f'# Library\n\n## Regular\n\n## Expert\n\n**[Expert]({target})**\n<a href="{target}">image</a>\n'
        self.detail = readback.detail.decode("utf-8") + "\n"
        self.ledger = deepcopy(readback.ledger)
        self.paths = {
            github.INDEX: lambda: self.index,
            github.LEDGER: lambda: json.dumps(self.ledger) + "\n",
            f"{github.LIBRARY}/{target}": lambda: self.detail,
        }
        self.inventory = [dict(name=row["name"], id=row["id"], size=row["size"],
                               digest="sha256:" + row["sha256"], state="uploaded",
                               browser_download_url=LIBRARY_RELEASE + row["name"])
                          for row in self.ledger["assets"]]
        self.ref_calls, self.file_calls, self.assets_calls = [], [], []
        self.changed_main = False
        self.changed_assets = False
        self.bad_blob = False

    def ref(self, branch):
        if branch != "main":
            raise AssertionError("wrong ref")
        self.ref_calls.append(branch)
        return "f" * 40 if self.changed_main and len(self.ref_calls) == 2 else HEAD

    def file(self, head, path):
        if head != HEAD or path not in self.paths:
            raise AssertionError("wrong file selector")
        self.file_calls.append(path)
        result = blob(self.paths[path]())
        return ("0" * 40, result[1]) if self.bad_blob else result

    def assets(self, release):
        if release != 100:
            raise AssertionError("wrong release")
        self.assets_calls.append(release)
        inventory = deepcopy(self.inventory)
        if self.changed_assets and len(self.assets_calls) == 2:
            inventory[0]["id"] += 5
        return inventory


class PublicMetadataProofTest(unittest.TestCase):
    def setUp(self):
        self.source, self.old_readback, self.row, _ = fixture()
        self.reader = AnonymousReader(self.source, self.old_readback, self.row)
        self.factory = Mock(return_value=self.reader)
        self.renderer = Mock(return_value=self.reader.detail.encode("utf-8"))

    def read(self, **kwargs):
        return github.read_current_github_proof(self.source, self.factory, self.renderer, **kwargs)

    def test_default_off_and_authenticated_lane_inert(self):
        self.assertIsNone(self.read())
        self.factory.assert_not_called()
        self.reader._ordinary_contents = True
        self.assertIsNone(self.read(enabled=True))
        self.assertFalse(self.reader.ref_calls or self.reader.file_calls or self.reader.assets_calls)
        self.renderer.assert_not_called()

    def test_exact_public_reader_and_metadata_not_binary(self):
        proof = self.read(enabled=True)
        self.assertIsNotNone(proof)
        readback, row, detail = proof
        self.assertIs(type(readback), ReleaseMetadataReadback)
        self.assertFalse(hasattr(readback, "png"))
        self.assertFalse(hasattr(readback, "profile"))
        self.assertEqual(row, self.row)
        self.assertEqual(self.reader.ref_calls, ["main", "main"])
        self.assertEqual(self.reader.file_calls, [github.LEDGER, github.INDEX,
                                                    f"{github.LIBRARY}/cursors/{self.reader.stem}.md"])
        self.assertEqual(self.reader.assets_calls, [100, 100])
        self.renderer.assert_called_once_with(self.row, {
            self.reader.stem + ".png": self.source.digest,
            self.reader.stem + ".pointify": self.old_readback.ledger["assets"][1]["sha256"],
        })
        receipt = verify_writer_receipt(self.source, readback, exact_writer_row=row,
                                        exact_rendered_detail=detail)
        self.assertIsNotNone(resolve_share_link(self.source.publication_id, self.source.digest,
                                               self.source, readback, (receipt,), enabled=True))

    def test_missing_expert_ledger_is_denied_before_release_calls(self):
        self.reader.ledger["assets"] = []
        self.assertIsNone(self.read(enabled=True))
        self.assertEqual(self.reader.file_calls, [github.LEDGER])
        self.assertEqual(self.reader.assets_calls, [])
        self.renderer.assert_not_called()

    def test_full_single_release_page_is_not_complete(self):
        for number in range(97):
            self.reader.inventory.append({"id": 1000 + number,
                                          "name": f"cursor-{number:064x}.png"})
        self.assertEqual(len(self.reader.inventory), 99)
        self.assertIsNotNone(self.read(enabled=True))
        self.reader.inventory.append({"id": 1097, "name": f"cursor-{97:064x}.png"})
        self.reader.assets_calls.clear()
        self.renderer.reset_mock()
        self.assertEqual(len(self.reader.inventory), 100)
        self.assertIsNone(self.read(enabled=True))
        self.assertEqual(self.reader.assets_calls, [100])
        self.renderer.assert_not_called()

    def test_stale_official_metadata_and_duplicate_assets_denied(self):
        for key, value in (("digest", "sha256:" + "f" * 64), ("size", 1),
                           ("id", 99), ("state", "new"),
                           ("browser_download_url", "https://example.invalid/other.png")):
            with self.subTest(key=key):
                self.reader = AnonymousReader(self.source, self.old_readback, self.row)
                self.factory.return_value = self.reader
                self.reader.inventory[0][key] = value
                self.assertIsNone(self.read(enabled=True))
        self.reader = AnonymousReader(self.source, self.old_readback, self.row)
        self.factory.return_value = self.reader
        self.reader.inventory[0].pop("digest")
        self.assertIsNone(self.read(enabled=True))
        self.reader = AnonymousReader(self.source, self.old_readback, self.row)
        self.factory.return_value = self.reader
        self.reader.inventory.append(dict(self.reader.inventory[0]))
        self.assertIsNone(self.read(enabled=True))

    def test_current_main_blob_page_and_release_recheck(self):
        for field in ("changed_main", "changed_assets", "bad_blob"):
            with self.subTest(field=field):
                self.reader = AnonymousReader(self.source, self.old_readback, self.row)
                self.factory.return_value = self.reader
                setattr(self.reader, field, True)
                self.assertIsNone(self.read(enabled=True))
        self.reader = AnonymousReader(self.source, self.old_readback, self.row)
        self.factory.return_value = self.reader
        self.reader.index = self.reader.index.replace("## Expert", "## Other")
        self.assertIsNone(self.read(enabled=True))
        self.reader = AnonymousReader(self.source, self.old_readback, self.row)
        self.factory.return_value = self.reader
        self.reader.detail = "# Unexpected detail\n"
        self.assertIsNone(self.read(enabled=True))

    def test_full_orchestration_requires_fresh_source_and_exact_receipt_key(self):
        current = Mock(return_value=self.source)
        public = lambda witness: github.read_current_github_proof(witness, self.factory, self.renderer, enabled=True)
        link = prove_current_share_link(self.source.publication_id, self.source.digest, current, public, enabled=True)
        self.assertIsNotNone(link)
        self.assertEqual(current.call_count, 2)
        self.reader = AnonymousReader(self.source, self.old_readback, self.row)
        self.factory.return_value = self.reader
        self.assertIsNone(prove_current_share_link(self.source.publication_id, self.source.digest, current,
                                                   public, enabled=True, expected_key="0" * 64))
        self.reader = AnonymousReader(self.source, self.old_readback, self.row)
        self.factory.return_value = self.reader
        current.side_effect = [self.source, None]
        self.assertIsNone(prove_current_share_link(self.source.publication_id, self.source.digest, current,
                                                   public, enabled=True))


if __name__ == "__main__":
    unittest.main()
