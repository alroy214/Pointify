import unittest
from hashlib import sha256

import library_release_assets as library


def row(name, data=b"fixture", number=1):
    return {"name": name, "id": number, "size": len(data), "state": "uploaded",
            "digest": "sha256:" + sha256(data).hexdigest(),
            "browser_download_url": library.LIBRARY_RELEASE + name}


def fixture():
    def entry(kind, stem):
        digest = sha256(b"fixture").hexdigest()
        return {"row": {"kind": kind, "stem": stem, "caption": "Vector", "publishedAt": None},
                "pngDigest": digest, "profileDigest": digest}

    regular, expert = (entry("vector", "cursor-" + "1" * 64), entry("expert", "cursor-" + "2" * 64))
    assets = {e["row"]["stem"] + suffix: b"fixture" for e in (regular, expert)
              for suffix in (".png", ".pointify")}
    return ({"revision": "same", "complete": True, "rows": [regular]},
            {"revision": "same", "complete": True, "rows": [expert]}, assets)


class FakeRelease(library.LibraryRelease):
    def __init__(self, responses):
        self.responses = iter(responses)
        self.requests = []

    def _call(self, method, url, *args):
        self.requests.append((method, url))
        return next(self.responses)


class AssetsTest(unittest.TestCase):
    def test_pagination_has_actual_terminal_page_and_rejects_duplicates_or_redirects(self):
        first = [row("cursor-" + f"{i:064x}" + ".png", number=i + 1) for i in range(100)]
        following = row("cursor-" + f"{100:064x}" + ".png", number=101)
        url = "https://api.github.com/repositories/1485379041/releases/8/assets?page=2&per_page=100"
        r = FakeRelease([(first, f'<{url}>; rel="next"'), ([following], None)])
        self.assertEqual(101, len(r.list_assets(8)))
        self.assertTrue(r.requests[-1][1].endswith("page=2"))
        for responses in (
            [(first, None), ([first[0]], None)],
            [(first, '<https://other.invalid/>; rel="next"')],
            [([first[0]], f'<{url}>; rel="next"')],
            [(first, None), ([following | {"id": first[0]["id"]}], None)],
        ):
            with self.assertRaises(library.Unavailable):
                FakeRelease(responses).list_assets(8)

    def test_exact_release_and_independent_read_after_upload(self):
        current = fixture()
        rel = {"id": 8, "tag_name": library.TAG, "draft": False, "prerelease": True}
        rows = [row(name, data, number=i) for i, (name, data) in enumerate(current[2].items(), 1)]
        r = FakeRelease([(rel, None), (rows[:-1], None), (rel, None), (rows[-1], None),
                         (rel, None), (rows, None)])
        proof = library.confirm_library_assets(r, lambda: current, upload=True)
        self.assertEqual({item["name"]: item["digest"][7:] for item in rows}, proof)
        posts = [url for method, url in r.requests if method == "POST"]
        self.assertEqual([library.UPLOAD + "/releases/8/assets?name=" + rows[-1]["name"]], posts)
        self.assertFalse(any("community-gallery" in url for _, url in r.requests))

    def test_no_upload_on_digest_conflict_stale_missing_or_incomplete(self):
        current = fixture()
        rel = {"id": 8, "tag_name": library.TAG, "draft": False, "prerelease": True}
        rows = [row(name, data, number=i) for i, (name, data) in enumerate(current[2].items(), 1)]
        later = fixture()
        later[0]["revision"] = later[1]["revision"] = "new"
        snapshots = iter((current, later))
        tests = [
            ([(rel, None), (rows[:-1], None), (rel, None)], lambda: next(snapshots), True),
            ([(rel, None), ([rows[0] | {"digest": "sha256:" + "b" * 64}], None)], lambda: current, True),
            ([(rel, None), (rows[:-1], None)], lambda: current, False),
            ([], lambda: (current[0] | {"complete": False}, current[1], current[2]), True),
            ([], lambda: (current[0], current[1] | {"revision": "other"}, current[2]), True),
            ([(rel | {"tag_name": "community-gallery"}, None)], lambda: current, True),
        ]
        for responses, read, enabled in tests:
            adapter = FakeRelease(responses)
            with self.assertRaises(library.Unavailable):
                library.confirm_library_assets(adapter, read, upload=enabled)
            self.assertTrue(all(method == "GET" for method, url in adapter.requests))

    def test_upload_reply_is_not_confirmation(self):
        current = fixture()
        rel = {"id": 8, "tag_name": library.TAG, "draft": False, "prerelease": True}
        rows = [row(name, data, number=i) for i, (name, data) in enumerate(current[2].items(), 1)]
        adapter = FakeRelease([(rel, None), (rows[:-1], None), (rel, None), (rows[-1], None),
                               (rel, None), (rows[:-1], None)])
        with self.assertRaises(library.Unavailable):
            library.confirm_library_assets(adapter, lambda: current, upload=True)
