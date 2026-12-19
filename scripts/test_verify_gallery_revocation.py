import hashlib
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location(
    "revocation", Path(__file__).with_name("verify-gallery-revocation.py")
)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def digest(content):
    return hashlib.sha256(content).hexdigest()


BASE = "https://github.com/alroy214/Pointify/releases/download/community-gallery-revocation-test/"
def camo(origin):
    return "https://camo.githubusercontent.com/" + "a" * 64 + "/" + origin.encode().hex()


URLS = (BASE + "preview.png", camo(BASE + "preview.png"), BASE + "cursor.pointify")
IMAGE, PROFILE, MISSING = (digest(content) for content in (b"fixture image", b"fixture profile", b"not found"))


class RevocationTests(unittest.TestCase):
    def setUp(self):
        self.fixture = [
            (name, {"url": url, "sha256": expected})
            for name, url, expected in zip(module.LOCATIONS, URLS, (IMAGE, IMAGE, PROFILE))
        ]
        self.fixture = dict(self.fixture)

    def run_phase(self, phase, results):
        replies = dict(zip(URLS, results))
        module.verify(phase, self.fixture, fetch=replies.__getitem__)

    def test_published_requires_original_bytes(self):
        self.run_phase("published", ((200, IMAGE), (200, IMAGE), (200, PROFILE)))
        with self.assertRaises(module.ProofFailed):
            self.run_phase("published", ((200, IMAGE), (200, IMAGE), (200, MISSING)))

    def test_retires_all_exact_urls(self):
        for phase in ("hidden", "deleted"):
            self.run_phase(phase, ((404, MISSING), (410, MISSING), (404, MISSING)))

    def test_camo_cache_bust_is_not_a_valid_fixture(self):
        self.fixture["github_image"]["url"] += "?v=2"
        with self.assertRaises(module.ProofFailed):
            self.run_phase("hidden", ((404, MISSING),) * 3)

    def test_cached_image_does_not_pass_when_origin_is_gone(self):
        with self.assertRaisesRegex(module.ProofFailed, "github_image"):
            self.run_phase("hidden", ((404, MISSING), (200, IMAGE), (404, MISSING)))

    def test_ambiguous_error_and_wrong_error_bytes_are_not_revocation(self):
        for status in (200, 401, 403, 429, 503):
            with self.assertRaisesRegex(module.ProofFailed, "download"):
                self.run_phase("deleted", ((404, MISSING), (404, MISSING), (status, MISSING)))
        with self.assertRaisesRegex(module.ProofFailed, "download"):
            self.run_phase("deleted", ((404, MISSING), (404, MISSING), (404, PROFILE)))

    def test_refuses_non_fixture_repo_tag(self):
        self.fixture["download"]["url"] = BASE.replace(
            "community-gallery-revocation-test", "stable") + "cursor.pointify"
        with self.assertRaises(module.ProofFailed):
            self.run_phase("deleted", ((404, MISSING),) * 3)

    def test_rejects_camo_for_unrelated_image(self):
        self.fixture["github_image"]["url"] = camo(BASE + "unrelated.png")
        with self.assertRaises(module.ProofFailed):
            self.run_phase("deleted", ((404, MISSING),) * 3)

    def test_redirect_does_not_escape_provider(self):
        policy = module.GitHubRedirect()
        with self.assertRaises(module.ProofFailed):
            policy.redirect_request(module.urllib.request.Request(URLS[0]), None,
                                    302, "", {}, "https://example.com/image.png")

    def test_rendered_readme_requires_image_and_clickable_download(self):
        page = (
            '<article class="markdown-body"><h3 id="user-content-latest-community-cursors">'
            f'</h3><img src="{URLS[1]}"><a href="{URLS[2]}">Download</a></article>'
        ).encode()
        module.verify_readme("published", self.fixture, page)
        for phase in ("hidden", "deleted"):
            with self.assertRaisesRegex(module.ProofFailed, "readme"):
                module.verify_readme(phase, self.fixture, page)

    def test_missing_or_incomplete_article_is_not_removal_evidence(self):
        for page in (b"<main>unavailable</main>",
                     b'<article class="markdown-body"></article>',
                     b'<article class="markdown-body"><h3 id="latest-community-cursors">'):
            with self.assertRaisesRegex(module.ProofFailed, "readme"):
                module.verify_readme("deleted", self.fixture, page)

    def test_retired_page_ignores_non_article_links(self):
        page = (
            f'<nav><a href="{URLS[2]}">Unrelated fixture navigation</a></nav>'
            '<article class="markdown-body"><h3 id="latest-community-cursors"></h3>'
            '<p>No community cursors</p></article>'
        ).encode()
        module.verify_readme("hidden", self.fixture, page)
        with self.assertRaisesRegex(module.ProofFailed, "readme"):
            module.verify_readme("published", self.fixture, page)

    def test_restore_uses_new_asset_urls_not_recycled_links(self):
        # When restored, the current files can match their expected bytes while literally
        # the original three addresses still have to pass the retired proof.
        self.run_phase("published", ((200, IMAGE), (200, IMAGE), (200, PROFILE)))
        self.run_phase("hidden", ((404, MISSING),) * 3)
        restored = {name: {"url": item["url"].replace("-test/", "-restore/"),
                           "sha256": item["sha256"]}
                    for name, item in self.fixture.items()}
        restored["github_image"]["url"] = camo(restored["preview"]["url"])
        self.assertFalse(set(i["url"] for i in restored.values()) & set(URLS))
        module.verify("published", restored, fetch=lambda url: (200, PROFILE if
                      url.endswith(".pointify") else IMAGE))
        self.run_phase("deleted", ((404, MISSING),) * 3)
