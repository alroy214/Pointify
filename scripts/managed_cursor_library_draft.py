"""Dedicated library release draft: no publication, deletion, or replacement."""
import re

from library_release_assets import API, LIBRARY_RELEASE, REPO, TAG, LibraryRelease, Unavailable, _check_id

_LOCAL_REPO = "https://github.com/" + REPO
TITLE = "Pointify Community Cursor Library assets"
_BODY = "Verified assets for Pointify's moderated community cursor library. Not an Android release."
_TAG_SLUG = re.compile(r"(?:community-cursor-library|untagged-[A-Fa-f0-9]{8,64})")
PAGE_SIZE = 20
PAGES = 20


class DraftLibraryRelease(LibraryRelease):
    def __init__(self, token, exact_main):
        super().__init__(token)
        if type(exact_main) is not str or not re.fullmatch(r"[a-f0-9]{40}", exact_main):
            raise Unavailable()
        self.main = exact_main
        self.record = None
        self.expected_names = None

    def _validate(self, row):
        if (type(row) is not dict or row.get("tag_name") != TAG or row.get("name") != TITLE
                or row.get("body") != _BODY or row.get("prerelease") is not True
                or type(row.get("draft")) is not bool):
            raise Unavailable()
        release = row.get("id")
        _check_id(release)
        if row.get("url") != API + f"/releases/{release}":
            raise Unavailable()
        html = row.get("html_url")
        prefix = _LOCAL_REPO + "/releases/tag/"
        if type(html) is not str or not html.startswith(prefix) or _TAG_SLUG.fullmatch(html[len(prefix):]) is None:
            raise Unavailable()
        slug = html[len(prefix):]
        if row["draft"] is False and slug != TAG:
            raise Unavailable()
        return release, row["draft"], slug

    def _find(self):
        seen, found = set(), []
        # Continue through a terminal short page. Do not create on a truncated search.
        for page in range(1, PAGES + 1):
            rows, _ = self._call("GET", API + f"/releases?per_page={PAGE_SIZE}&page={page}")
            if type(rows) is not list or len(rows) > PAGE_SIZE:
                raise Unavailable()
            for row in rows:
                if type(row) is not dict or type(row.get("tag_name")) is not str:
                    raise Unavailable()
                release = row.get("id")
                _check_id(release)
                if release in seen:
                    raise Unavailable()
                seen.add(release)
                if row["tag_name"] == TAG:
                    found.append(self._validate(row))
            if len(rows) < PAGE_SIZE:
                if len(found) > 1:
                    raise Unavailable()
                return found[0] if found else None
        raise Unavailable()

    def prepare(self, *, create=False, expected_names=None):
        if type(create) is not bool:
            raise Unavailable()
        selected = self._find()
        if selected is None and create:
            if not expected_names:
                raise Unavailable()
            row, _ = self._call("POST", API + "/releases", data=self._json_draft())
            selected = self._validate(row)
            if selected[1] is not True or self._find() != selected:
                raise Unavailable()
        if selected is None:
            raise Unavailable()
        self.record = selected
        self.expected_names = expected_names
        return selected[1]

    def _json_draft(self):
        import json
        return json.dumps({"tag_name": TAG, "target_commitish": self.main, "name": TITLE, "body": _BODY,
                           "draft": True, "prerelease": True, "make_latest": "false",
                           "generate_release_notes": False}, separators=(",", ":")).encode("ascii")

    def release_id(self):
        if self.record is None:
            raise Unavailable()
        release, _, _ = self.record
        current, _ = self._call("GET", API + f"/releases/{release}")
        if self._validate(current) != self.record:
            raise Unavailable()
        return release

    def _listing_row(self, row):
        if type(row) is not dict or self.record is None:
            raise Unavailable()
        number = row.get("id")
        _check_id(number)
        name = row.get("name")
        if type(name) is not str or row.get("url") != API + f"/releases/assets/{number}":
            raise Unavailable()
        _, draft, slug = self.record
        canonical = LIBRARY_RELEASE + name
        draft_url = _LOCAL_REPO + f"/releases/download/{slug}/" + name
        if row.get("browser_download_url") != canonical and (not draft or row.get("browser_download_url") != draft_url):
            raise Unavailable()
        return row | {"browser_download_url": canonical}

    def list_assets(self, release):
        rows = super().list_assets(release)
        if self.record[1] is True and (self.expected_names is None or rows.keys() - self.expected_names):
            raise Unavailable()
        return rows

    def upload_asset(self, release, name, payload):
        if (self.record is None or self.record[1] is not True or self.release_id() != release
                or self.expected_names is None or name not in self.expected_names):
            raise Unavailable()
        return self._listing_row(super().upload_asset(release, name, payload))
