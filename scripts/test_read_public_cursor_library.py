"""Offline verified-library reader contract tests, no network calls."""
from dataclasses import replace
from hashlib import sha256
import json
import unittest

from library_release_assets import Unavailable, _manifest
from read_public_cursor_library import (
    ORIGIN, CatalogReply, FileReply, ManifestReply, read_verified_library_snapshot,
)

DAY = "2026-01-01T00:00:00Z"


def canonical(value):
    return json.dumps(value, separators=(",", ":"), sort_keys=True).encode("ascii")


class Fixture:
    def __init__(self):
        rows, self.assets = {"vector": [], "expert": []}, {}
        manifest = []
        for i, kind in enumerate(rows, start=1):
            stem = "cursor-" + str(i) * 64
            row = {"kind": kind, "publishedAt": DAY, "stem": stem,
                   "caption": "Vector" if kind == "vector" else "Expert"}
            entry = {"row": row}
            for suffix, key in (("png", "pngDigest"), ("pointify", "profileDigest")):
                name = stem + "." + suffix
                blob = (kind + "-" + suffix).encode()
                self.assets[name] = blob
                entry[key] = sha256(blob).hexdigest()
                manifest.append({"file": name, "bytes": len(blob), "sha256": entry[key]})
            rows[kind].append(entry)
        self.revision = sha256(canonical(rows)).hexdigest()
        self.sources = tuple({"revision": self.revision, "complete": True, "rows": rows[kind]} for kind in rows)
        self.data = {"schema": 1, "revision": self.revision, "assets": sorted(manifest, key=lambda row: row["file"])}
        self.file_reads, self.manifest_reads = [], 0

    def manifest(self, *, max_bytes, timeout):
        assert 0 < timeout <= 45 and max_bytes == 350_000
        self.manifest_reads += 1
        return ManifestReply(ORIGIN, canonical(self.data))

    def catalog(self, revision, *, max_bytes, timeout):
        assert revision == self.revision and max_bytes == 350_000 and timeout > 0
        return CatalogReply(ORIGIN, *self.sources)

    def file(self, revision, name, *, sha256_digest, max_bytes, timeout):
        assert revision == self.revision and max_bytes == len(self.assets[name]) and timeout > 0
        assert sha256_digest == sha256(self.assets[name]).hexdigest()
        self.file_reads.append(name)
        return FileReply(ORIGIN, revision, name, self.assets[name])

    def read(self, **kwargs):
        inputs = {"read_manifest": self.manifest, "read_catalog": self.catalog, "read_file": self.file, "clock": lambda: 0}
        return read_verified_library_snapshot(**(inputs | kwargs))


class LibraryReaderTests(unittest.TestCase):
    def test_exact_mixed_sources_match_existing_publisher_contract(self):
        fixture = Fixture()
        snapshot = fixture.read()
        self.assertEqual((*fixture.sources, fixture.assets), snapshot)
        self.assertEqual((2, 4), (fixture.manifest_reads, len(fixture.file_reads)))
        revision, digests, assets = _manifest(lambda: snapshot)
        self.assertEqual(fixture.revision, revision)
        self.assertEqual(fixture.assets, assets)
        self.assertEqual({row["file"]: row["sha256"] for row in fixture.data["assets"]}, digests)

    def test_undated_expert_row_is_covered_by_exact_catalog_revision_and_assets(self):
        fixture = Fixture()
        regular, expert = fixture.sources
        expert["rows"][0]["row"]["publishedAt"] = None
        fixture.revision = sha256(canonical({"vector": regular["rows"], "expert": expert["rows"]})).hexdigest()
        for side in fixture.sources:
            side["revision"] = fixture.revision
        fixture.data["revision"] = fixture.revision
        _, verified_expert, files = fixture.read()
        self.assertIsNone(verified_expert["rows"][0]["row"]["publishedAt"])
        self.assertEqual(fixture.assets, files)
        expert["rows"][0]["row"]["publishedAt"] = DAY  # changed metadata is not covered by the prior revision
        with self.assertRaises(Unavailable):
            fixture.read()

    def test_wrong_origin_bad_schema_or_malformed_catalog_fail_before_any_file(self):
        fixture = Fixture()
        with self.assertRaises(Unavailable):
            fixture.read(read_manifest=lambda **_: ManifestReply("https://example.invalid", canonical(fixture.data)))
        for data in (fixture.data | {"rawId": "private"}, fixture.data | {"schema": True},
                     fixture.data | {"assets": fixture.data["assets"][:-1]}):
            with self.assertRaises(Unavailable):
                fixture.read(read_manifest=lambda **_: ManifestReply(ORIGIN, canonical(data)))
        fixture.sources[1]["rows"][0]["row"]["publishedAt"] = "2026-01-02T00:00:00Z"
        with self.assertRaises(Unavailable):
            fixture.read()
        self.assertFalse(fixture.file_reads)

    def test_wrong_file_revision_origin_or_even_equal_length_change_stops_output(self):
        for change in ({"revision": "0" * 64}, {"origin": "https://example.invalid"},
                       {"name": "unused"}, {"body": b"vector-bad"}):
            fixture = Fixture()
            with self.assertRaises(Unavailable):
                fixture.read(read_file=lambda *args, **kwargs: replace(fixture.file(*args, **kwargs), **change))
            self.assertEqual(1, len(fixture.file_reads))

    def test_changed_or_failed_final_manifest_yields_no_snapshot(self):
        fixture = Fixture()

        def read_manifest(**budget):
            response = fixture.manifest(**budget)
            if fixture.manifest_reads == 2:
                return ManifestReply(ORIGIN, canonical(fixture.data | {"revision": "0" * 64}))
            return response

        with self.assertRaises(Unavailable):
            fixture.read(read_manifest=read_manifest)
        self.assertEqual((2, 4), (fixture.manifest_reads, len(fixture.file_reads)))
