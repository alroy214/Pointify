from collections import deque
import unittest
from unittest.mock import Mock, patch

import github_cursor_library_candidate as candidate
from library_release_assets import Unavailable


MAIN = "a" * 40
TREE = "b" * 40
NEW_TREE = "c" * 40
COMMIT = "d" * 40
DOC = "docs/community-cursor-library/README.md"
FILES = {DOC: "# Pointify library\n"}


def ref(name, sha):
    return {"ref": name, "object": {"type": "commit", "sha": sha}}


def pr():
    return {"state": "open", "draft": True, "number": 81,
            "head": {"ref": candidate.BRANCH, "repo": {"full_name": candidate.REPO}},
            "base": {"ref": "main", "repo": {"full_name": candidate.REPO}}}


class GitHubFixture:
    def __init__(self, *, main=MAIN, tip=MAIN, compare=None):
        self.main = main
        self.tip = tip
        self.compare = compare
        self.calls = []
        self.mains = deque()
        self.pull = []

    def call(self, method, path, **kwargs):
        self.calls.append((method, path, kwargs.get("data")))
        if path == "/git/ref/heads/main":
            value = self.mains.popleft() if self.mains else self.main
            return ref(candidate.MAIN, value)
        if path == "/git/ref/heads/" + candidate.BRANCH:
            return ref(candidate.REF, self.tip)
        if path.startswith("/git/commits/"):
            return {"tree": {"sha": TREE}}
        if path.startswith("/git/trees/"):
            return {"sha": TREE, "truncated": False, "tree": []}
        if path.startswith("/compare/"):
            return self.compare
        if path == "/git/trees":
            return {"sha": NEW_TREE}
        if path == "/git/commits":
            return {"sha": COMMIT}
        if path == "/git/refs/heads/" + candidate.BRANCH:
            self.tip = kwargs["data"]["sha"]
            return ref(candidate.REF, self.tip)
        if path.startswith("/pulls?"):
            return self.pull
        if path == "/pulls":
            return pr()
        raise AssertionError((method, path))


class CursorLibraryCandidateTest(unittest.TestCase):
    def test_generated_docs_stage_on_fixed_candidate_branch_and_open_normal_draft(self):
        gh = GitHubFixture()
        sink = candidate.LibraryCandidate(gh, MAIN)
        self.assertEqual(frozenset(), sink.read_moderated_stems())
        self.assertEqual(81, sink.stage(FILES, (), ()))
        writes = [x for x in gh.calls if x[0] != "GET"]
        self.assertEqual(["/git/trees", "/git/commits", "/git/refs/heads/" + candidate.BRANCH, "/pulls"],
                         [path for _, path, _ in writes])
        self.assertEqual(DOC, writes[0][2]["tree"][0]["path"])
        self.assertFalse(writes[2][2]["force"])
        self.assertEqual(("main", candidate.BRANCH, True),
                         tuple(writes[3][2][key] for key in ("base", "head", "draft")))

    def test_writer_stages_candidate_without_posting_a_review(self):
        gh = GitHubFixture()
        sink = candidate.LibraryCandidate(gh, MAIN, open_review=False)
        self.assertEqual(COMMIT, sink.stage(FILES, (), ()))
        writes = [path for method, path, _ in gh.calls if method != "GET"]
        self.assertEqual(["/git/trees", "/git/commits", "/git/refs/heads/" + candidate.BRANCH], writes)
        self.assertNotIn("/pulls", writes)

    def test_strictly_behind_seed_parents_candidate_on_exact_main_without_force_or_pr(self):
        seed = "7" * 40
        gh = GitHubFixture(tip=seed, compare={"status": "behind", "base_commit": {"sha": MAIN},
                                            "merge_base_commit": {"sha": seed}, "ahead_by": 0, "behind_by": 1})
        sink = candidate.LibraryCandidate(gh, MAIN, open_review=False)
        self.assertEqual(COMMIT, sink.stage(FILES, (), ()))
        self.assertIn(("GET", "/git/commits/" + MAIN, None), gh.calls)
        self.assertNotIn(("GET", "/git/commits/" + seed, None), gh.calls)
        commit = next(data for method, path, data in gh.calls if method == "POST" and path == "/git/commits")
        self.assertEqual([MAIN], commit["parents"])
        write = [(path, data) for method, path, data in gh.calls if method == "PATCH"]
        self.assertEqual([("/git/refs/heads/" + candidate.BRANCH, {"sha": COMMIT, "force": False})], write)
        self.assertNotIn("/pulls", [path for method, path, _ in gh.calls if method == "POST"])

    def test_divergent_ambiguous_or_too_far_behind_seed_cannot_stage(self):
        seed = "7" * 40
        comparison = {"status": "behind", "base_commit": {"sha": MAIN},
                      "merge_base_commit": {"sha": seed}, "ahead_by": 0, "behind_by": 1}
        for delta in ({"status": "diverged"}, {"ahead_by": 1}, {"ahead_by": False}, {"behind_by": 0},
                      {"behind_by": candidate.MAX_BEHIND + 1}, {"base_commit": {"sha": seed}},
                      {"merge_base_commit": {"sha": "8" * 40}}):
            gh = GitHubFixture(tip=seed, compare=comparison | delta)
            with self.assertRaises(Unavailable):
                candidate.LibraryCandidate(gh, MAIN).stage(FILES, (), ())
            self.assertTrue(all(method == "GET" for method, _, _ in gh.calls))

    def test_main_drift_and_delete_or_outside_path_never_update_ref(self):
        for files, stale, drift in (({"README.md": "x\n"}, (), False),
                                    (FILES, ("obsolete",), False), (FILES, (), True)):
            gh = GitHubFixture()
            if drift:
                gh.mains.extend([MAIN, "4" * 40])
            with self.assertRaises(Unavailable):
                candidate.LibraryCandidate(gh, MAIN).stage(files, stale, ())
            self.assertFalse(any(method in ("PATCH", "DELETE") for method, _, _ in gh.calls))

    def test_existing_branch_cannot_carry_unmanaged_or_obsolete_changes(self):
        for path in ("README.md", "docs/community-cursor-library/cursors/cursor-" + "9" * 64 + ".md"):
            gh = GitHubFixture(tip=COMMIT, compare={"status": "ahead", "merge_base_commit": {"sha": MAIN},
                                                     "behind_by": 0, "files": [{"filename": path, "status": "added"}]})
            with self.assertRaises(Unavailable):
                candidate.LibraryCandidate(gh, MAIN).stage(FILES, (), ())
            self.assertTrue(all(method == "GET" for method, _, _ in gh.calls))

    def test_only_previously_moderated_exact_retirement_can_stage_a_candidate_deletion(self):
        stem = "cursor-" + "9" * 64
        exact = "docs/community-cursor-library/cursors/" + stem + ".md"
        for path, should_stage in ((exact, True), ("README.md", False),
                                   (exact.replace("9", "8"), False)):
            gh = GitHubFixture()
            sink = candidate.LibraryCandidate(gh, MAIN)
            with patch.object(sink, "read_moderated_stems", return_value=frozenset({stem})):
                if not should_stage:
                    with self.assertRaises(Unavailable):
                        sink.stage(FILES, (path,), (stem,))
                    self.assertEqual([], gh.calls)
                    continue
                self.assertEqual(81, sink.stage(FILES, (path,), (stem,)))
            writes = [call for call in gh.calls if call[0] != "GET"]
            deletion = writes[0][2]["tree"][-1]
            self.assertEqual({"path": exact, "mode": "100644", "type": "blob", "sha": None}, deletion)
            self.assertTrue(all(call[0] != "DELETE" and "releases" not in call[1] for call in writes))
            self.assertEqual(("/git/refs/heads/" + candidate.BRANCH, False),
                             (writes[2][1], writes[2][2]["force"]))

    def test_composition_never_opts_into_asset_write(self):
        gh = GitHubFixture()
        release = Mock()
        with patch("stage_moderated_cursor_library.stage_moderated_library", return_value=81) as run:
            self.assertEqual(81, candidate.prepare_library_review(
                github=gh, release=release, main=MAIN, read_manifest=Mock(),
                read_catalog=Mock(), read_file=Mock()))
        self.assertIs(run.call_args.kwargs["upload"], False)
        release.assert_not_called()
