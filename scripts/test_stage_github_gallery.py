from base64 import b64encode
from hashlib import sha256
from io import BytesIO
import json
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from PIL import Image

from firebase_gallery_catalog import Unavailable
from firebase_gallery_sources import (
    PREFIX, _expert_publication_time, _listed, package_selected_profile, read_verified_sources,
)
from firestore_server import Timestamp
from stage_github_gallery import build, cursor_caption

README = """# Pointify
### Featured cursors
| **Neon Edge** | **Amethyst** | **Phantom** |
<!-- community-gallery:begin -->
old
<!-- community-gallery:end -->
footer
"""
STAMP = "2026-12-18T00:00:00Z"
CUTOFF = "2026-12-19T00:00:00Z"


class Firebase:
    prefix = PREFIX
    enabled = True
    def transact(self, callback, *, read_only):
        assert read_only is True
        value, writes = callback("same-snapshot")
        assert not writes
        return value

    def read(self, tx, *paths, mask):
        assert tx == "same-snapshot"
        assert paths == (("config", "community"), ("config", "communityGallery"))
        return [SimpleNamespace(fields={"enabled": self.enabled, "publicReadEnabled": True})] * 2


def mock_package(db, tx, binding):
    assert tx == "same-snapshot"
    shape = {"shape": "Arrow", "fill": -1, "outline": -2, "opacity": 1, "size": 28, "stroke": 1}
    if binding["kind"] == "expert":
        output = BytesIO()
        Image.new("RGBA", (8, 16), (35, 110, 170, 255)).save(output, format="PNG")
        shape["image"] = b64encode(output.getvalue()).decode("ascii")
    return json.dumps(shape).encode()


class GitHubGallery(unittest.TestCase):
    def test_captions_use_exact_curated_artwork_not_profile_text(self):
        image = b"exact selected artwork"
        known = ("expert", sha256(image).hexdigest())
        profile = json.dumps({"image": b64encode(image).decode(), "name": "untrusted | header"}).encode()
        with patch.dict("stage_github_gallery.CAPTIONS", {known: "Fire"}):
            self.assertEqual(cursor_caption("expert", profile), "Fire")
            self.assertEqual(cursor_caption("vector", profile), "Vector")
        self.assertEqual(cursor_caption("expert", profile), "Expert")

    @patch("stage_github_gallery.package_selected_profile", side_effect=mock_package)
    @patch("stage_github_gallery.read_verified_sources")
    def test_mixed_newest_three_and_preserve_featured(self, source, package):
        newest = "2026-12-18T21:00:00Z"
        newer = "2026-12-18T01:00:00Z"
        vectors = [{"sourceId": "fixture_1", "publishedAt": newest},
                   {"sourceId": "fixture_2", "publishedAt": STAMP},
                   {"sourceId": "fixture_3", "publishedAt": "2026-12-17T00:00:00Z"}]
        expert = [{"sourceId": "a" * 64, "ownerUid": "fixture", "publishedAt": newer}]
        source.return_value = vectors, expert, True, True
        files = build(Firebase(), README, cutoff=CUTOFF)
        self.assertEqual(len(files), 7)
        pngs = [value for name, value in files.items() if name.endswith(".png")]
        self.assertEqual(len(pngs), 3)
        for png in pngs:
            with Image.open(BytesIO(png), formats=("PNG",)) as decoded:
                self.assertEqual(decoded.size, (100, 100))
                self.assertEqual(decoded.mode, "RGBA")
                self.assertGreater(decoded.getbbox()[2], 0)
        text = files["README.md"].decode()
        self.assertIn("| **Vector** | **Expert** | **Vector** |", text)
        self.assertIn("| :---: | :---: | :---: |", text)
        self.assertEqual(text.count('width="59"'), 3)
        self.assertEqual(sum("| [Download]" in line for line in text.splitlines()), 1)
        self.assertIn("| **Neon Edge** | **Amethyst** | **Phantom** |", text)
        self.assertTrue(text.endswith("footer\n"))
        self.assertNotIn("old\n", text)
        self.assertEqual(package.call_count, 3)

    @patch("stage_github_gallery.read_verified_sources")
    def test_explicit_empty_and_partial_reads_differ(self, source):
        source.return_value = [], [], True, True
        self.assertIn(b"No public Community cursors", build(Firebase(), README, cutoff=CUTOFF)["README.md"])
        source.return_value = [], [], False, True
        with self.assertRaises(Unavailable):
            build(Firebase(), README, cutoff=CUTOFF)

    @patch("stage_github_gallery.package_selected_profile", side_effect=Unavailable())
    @patch("stage_github_gallery.read_verified_sources")
    def test_failed_package_does_not_return_a_partial_bundle(self, source, package):
        source.return_value = [{"sourceId": "fixture_1", "publishedAt": STAMP}], [], True, True
        with self.assertRaises(Unavailable):
            build(Firebase(), README, cutoff=CUTOFF)

class ExpertPublicationClock(unittest.TestCase):
    @patch("firebase_gallery_sources._visibility", return_value=(True, {}))
    @patch("firebase_gallery_sources.resolve_expert_owner", return_value="fixture")
    @patch("firebase_gallery_sources._listed")
    def test_individual_hidden_expert_is_never_ranked(self, listed, owner, visibility):
        a, b = "a" * 64, "b" * 64
        base = {"status": "published", "ownerKey": sha256(b"fixture").hexdigest(),
                "mime": "image/png", "hotspotX": .5, "hotspotY": .5}
        listed.side_effect = [[], [(a, STAMP, base | {"publicationVisibility": "hidden"}), (b, STAMP, base)]]
        _, expert, _, _ = read_verified_sources(Firebase(), "same-snapshot")
        self.assertIn("publicationVisibility", listed.call_args.args[3])
        self.assertEqual([row["sourceId"] for row in expert], [b])
        self.assertEqual(owner.call_count, 1)

    @patch("firebase_gallery_sources._visible", return_value=True)
    def test_previous_binding_cannot_pack_hidden_expert(self, visible):
        ident = "a" * 64
        name = PREFIX + "/expertV2PublicMedia/" + ident
        binding = {"kind": "expert", "sourceId": ident, "ownerUid": "fixture", "publishedAt": STAMP}
        def query(method, endpoint, body):
            self.assertEqual(body["transaction"], "same-snapshot")
            self.assertIn("publicationVisibility", body["mask"]["fieldPaths"])
            return [{"readTime": CUTOFF, "found": {"name": name, "createTime": STAMP, "fields": {
                "status": {"stringValue": "published"}, "publicationVisibility": {"stringValue": "hidden"},
                "ownerKey": {"stringValue": sha256(b"fixture").hexdigest()},
            }}}]
        db = SimpleNamespace(prefix=PREFIX, path=lambda keys: PREFIX + "/" + "/".join(keys), request=query)
        with patch("firebase_gallery_artifacts.profile_artifact") as artifact:
            with self.assertRaises(Unavailable):
                package_selected_profile(db, "same-snapshot", binding)
            artifact.assert_not_called()

    def test_expert_legacy_scan_keeps_unstamped_rows(self):
        path = PREFIX + "/expertV2PublicMedia/" + "a" * 64
        raw = {"name": path, "createTime": "2026-12-18T02:01:02Z",
               "updateTime": "2026-12-19T01:00:00Z",
               "fields": {"status": {"stringValue": "published"}}}
        db = SimpleNamespace(path=lambda keys: PREFIX + "/" + "/".join(keys))
        def query(method, endpoint, body):
            self.assertEqual(body["transaction"], "same-snapshot")
            self.assertEqual([x["field"]["fieldPath"] for x in body["structuredQuery"]["orderBy"]], ["__name__"])
            return [{"document": raw}]
        db.request = query
        from firebase_gallery_catalog import ID
        rows = _listed(db, "same-snapshot", "expertV2PublicMedia", ("status", "publishedAt"), ID, expert=True)
        self.assertEqual(rows[0][1], raw["createTime"])

    def test_explicit_timestamp_wins_and_bad_values_fail_closed(self):
        explicit = Timestamp("2026-12-18T00:00:00Z")
        self.assertEqual(_expert_publication_time({"publishedAt": explicit}, "2026-12-18T23:00:00Z"), explicit)
        with self.assertRaises((Unavailable, ValueError, TypeError)):
            _expert_publication_time({"publishedAt": None}, "2026-12-18T23:00:00Z")
        with self.assertRaises((Unavailable, ValueError, TypeError)):
            _expert_publication_time({}, None)
