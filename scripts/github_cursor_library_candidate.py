"""Normal review PR sink for generated Pointify library docs; never targets main for writes."""
import re
from urllib.parse import urlencode

from library_release_assets import Unavailable
from render_creator_github_files import LIBRARY_DIR, STEM

BRANCH = "automation/community-cursor-library-candidate"
REF = "refs/heads/" + BRANCH
MAIN = "refs/heads/main"
REPO = "alroy214/Pointify"
SHA = re.compile(r"[a-f0-9]{40}")
MAX_FILES = 250
MAX_BEHIND = 32
MAX_BYTES = 1_000_000


def _sha(value):
    if type(value) is not str or SHA.fullmatch(value) is None:
        raise Unavailable()
    return value


def _path(path):
    if path == LIBRARY_DIR + "/README.md":
        return True
    prefix = LIBRARY_DIR + "/cursors/"
    return (type(path) is str and path.startswith(prefix) and path.endswith(".md")
            and STEM.fullmatch(path[len(prefix):-3]) is not None)


def _cursor_path(path):
    return _path(path) and path != LIBRARY_DIR + "/README.md"


class LibraryCandidate:
    """Use the existing pinned GitHub transport; caller supplies its already-approved token."""
    def __init__(self, client, main, *, open_review=True):
        if type(open_review) is not bool:
            raise Unavailable()
        self.client = client
        self.main = _sha(main)
        self.open_review = open_review

    def _managed_path(self, path):
        return _path(path)

    def _ref(self, ref):
        row = self.client.call("GET", "/git/ref/" + ref.removeprefix("refs/"))
        if type(row) is not dict or row.get("ref") != ref or row.get("object", {}).get("type") != "commit":
            raise Unavailable()
        return _sha(row["object"].get("sha"))

    def _tree_for(self, commit):
        return _sha(self.client.call("GET", "/git/commits/" + _sha(commit)).get("tree", {}).get("sha"))

    def _entries(self, tree):
        row = self.client.call("GET", "/git/trees/" + _sha(tree))
        if (type(row) is not dict or row.get("sha") != tree or row.get("truncated") is not False
                or type(row.get("tree")) is not list or len(row["tree"]) > 1500):
            raise Unavailable()
        result = {}
        for item in row["tree"]:
            name = item.get("path") if type(item) is dict else None
            if type(name) is not str or not name or name in result or "/" in name:
                raise Unavailable()
            _sha(item.get("sha"))
            result[name] = item
        return result

    def _subtree(self, tree, name):
        entry = self._entries(tree).get(name)
        if entry is None:
            return None
        if entry.get("type") != "tree" or entry.get("mode") != "040000":
            raise Unavailable()
        return entry["sha"]

    def assert_current_main(self):
        if self._ref(MAIN) != self.main:
            raise Unavailable()

    def read_moderated_stems(self):
        self.assert_current_main()
        docs = self._subtree(self._tree_for(self.main), "docs")
        managed = self._subtree(docs, "community-cursor-library") if docs else None
        cursors = self._subtree(managed, "cursors") if managed else None
        if managed:
            entries = self._entries(managed)
            if ("README.md" not in entries or entries["README.md"].get("mode") != "100644"
                    or entries["README.md"].get("type") != "blob" or entries.keys() - {"README.md", "cursors"}):
                raise Unavailable()
        result = set()
        for name, blob in (self._entries(cursors) if cursors else {}).items():
            if (not name.endswith(".md") or not STEM.fullmatch(name[:-3])
                    or blob.get("type") != "blob" or blob.get("mode") != "100644"):
                raise Unavailable()
            result.add(name[:-3])
        return frozenset(result)

    def _candidate_ok(self, tip, desired_paths, stale_paths):
        if self.main == tip:
            return tip, set()
        result = self.client.call("GET", f"/compare/{self.main}...{tip}")
        if type(result) is dict and result.get("status") == "behind":
            behind = result.get("behind_by")
            base, merger = result.get("base_commit"), result.get("merge_base_commit")
            if (type(base) is not dict or base.get("sha") != self.main
                    or type(merger) is not dict or merger.get("sha") != tip
                    or type(result.get("ahead_by")) is not int or result["ahead_by"] != 0
                    or type(behind) is not int or not 1 <= behind <= MAX_BEHIND):
                raise Unavailable()
            # The preseed tip is a strict ancestor of this exact main. Base
            # generated docs on main so the candidate update remains fast-forward.
            return self.main, set()
        if (type(result) is not dict or result.get("status") != "ahead"
                or result.get("merge_base_commit", {}).get("sha") != self.main
                or result.get("behind_by") != 0 or type(result.get("files")) is not list
                or not 1 <= len(result["files"]) <= MAX_FILES):
            raise Unavailable()
        removed = set()
        seen = set()
        for item in result["files"]:
            path = item.get("filename") if type(item) is dict else None
            status = item.get("status") if type(item) is dict else None
            if not self._managed_path(path) or path in seen:
                raise Unavailable()
            seen.add(path)
            if path in stale_paths and status == "removed":
                removed.add(path)
            elif path in stale_paths and status == "modified":
                pass  # Previously approved path still exists; the fresh plan retires it.
            elif path not in desired_paths or status not in ("added", "modified"):
                raise Unavailable()
        return tip, removed

    def _existing_review(self):
        query = urlencode({"state": "open", "head": "alroy214:" + BRANCH, "base": "main", "per_page": 2})
        found = self.client.call("GET", "/pulls?" + query)
        if type(found) is not list or len(found) > 1:
            raise Unavailable()
        return self._validate_review(found[0]) if found else None

    def _open_review(self):
        existing = self._existing_review()
        if existing is not None:
            return existing
        review = self.client.call("POST", "/pulls", data={
                "head": BRANCH, "base": "main", "draft": True,
                "title": "Review the generated Pointify community cursor library",
                "body": "Refs #408. Generated library pages only; ordinary review is required.",
        })
        return self._validate_review(review)

    @staticmethod
    def _validate_review(review):
        if (type(review) is not dict or review.get("state") != "open" or review.get("draft") is not True
                or review.get("head", {}).get("ref") != BRANCH or review.get("base", {}).get("ref") != "main"
                or review.get("head", {}).get("repo", {}).get("full_name") != REPO
                or review.get("base", {}).get("repo", {}).get("full_name") != REPO
                or type(review.get("number")) is not int or review["number"] <= 0):
            raise Unavailable()
        return review["number"]

    def _staging_tip(self):
        return self._ref(REF)

    def _publish_candidate(self, tip, commit):
        updated = self.client.call("PATCH", "/git/refs/heads/" + BRANCH, data={"sha": commit, "force": False})
        if type(updated) is not dict or updated.get("ref") != REF or self._ref(REF) != commit:
            raise Unavailable()

    def _check_staging_review(self):
        self._existing_review()

    def stage(self, files, stale, retired, *, before_update=None):
        if (type(files) is not dict or not 1 <= len(files) <= MAX_FILES
                or LIBRARY_DIR + "/README.md" not in files or type(stale) is not tuple
                or type(retired) is not tuple or len(files) + len(stale) > MAX_FILES
                or (before_update is not None and not callable(before_update))
                or any(type(stem) is not str or not STEM.fullmatch(stem) for stem in retired)):
            raise Unavailable()
        prior = self.read_moderated_stems()
        desired = {path.removeprefix(LIBRARY_DIR + "/cursors/")[:-3] for path in files
                   if _cursor_path(path)}
        expected = tuple(sorted(prior - desired))
        exact_stale = tuple(f"{LIBRARY_DIR}/cursors/{stem}.md" for stem in expected)
        if retired != expected or stale != exact_stale:
            raise Unavailable()
        data = {}
        for path, text in files.items():
            if not self._managed_path(path) or type(text) is not str or not text.endswith("\n"):
                raise Unavailable()
            data[path] = text.encode("utf-8")
        if sum(map(len, data.values())) > MAX_BYTES or self._ref(MAIN) != self.main:
            raise Unavailable()
        tip = self._staging_tip()
        parent, removed = self._candidate_ok(tip or self.main, data.keys(), stale)
        self._check_staging_review()
        parent_tree = self._tree_for(parent)
        tree = [{"path": path, "mode": "100644", "type": "blob", "content": payload.decode("utf-8")}
                for path, payload in sorted(data.items())]
        # A null SHA changes only the candidate tree, never the source database or a release.
        tree += [{"path": path, "mode": "100644", "type": "blob", "sha": None}
                 for path in stale if path not in removed]
        next_tree = _sha(self.client.call("POST", "/git/trees", data={"base_tree": parent_tree, "tree": tree}).get("sha"))
        if self._ref(MAIN) != self.main or self._staging_tip() != tip:
            raise Unavailable()
        if next_tree == parent_tree:
            if before_update is not None:
                before_update()
            if parent == self.main:
                return None
            return self._open_review() if self.open_review else tip
        commit = _sha(self.client.call("POST", "/git/commits", data={
            "message": "Stage a complete Pointify community cursor library for review",
            "tree": next_tree, "parents": [parent],
        }).get("sha"))
        if self._ref(MAIN) != self.main or self._staging_tip() != tip:
            raise Unavailable()
        if before_update is not None:
            before_update()
            if self._ref(MAIN) != self.main or self._staging_tip() != tip:
                raise Unavailable()
        self._publish_candidate(tip, commit)
        return self._open_review() if self.open_review else commit


def prepare_library_review(*, github, release, main, read_current_snapshot=None,
                           read_manifest=None, read_catalog=None, read_file=None):
    """Bind the existing verified transport to a candidate branch; assets are read-only here."""
    from stage_moderated_cursor_library import stage_moderated_library

    candidate = LibraryCandidate(github, main)
    return stage_moderated_library(
        read_current_snapshot=read_current_snapshot, read_manifest=read_manifest,
        read_catalog=read_catalog, read_file=read_file, release=release, read_moderated_stems=candidate.read_moderated_stems,
        stage_candidate=candidate.stage, upload=False,
    )
