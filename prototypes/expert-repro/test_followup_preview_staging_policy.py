import copy
from pathlib import Path
import runpy
import unittest

POLICY = runpy.run_path(str(Path(__file__).with_name("followup-preview-staging-policy.py")))
HEAD = POLICY["HEAD"]
BASE = POLICY["BASE"]
BASE_SHA = POLICY["BASE_SHA"]
REPO = POLICY["REPOSITORY"]
SHA = "8" * 40


class FollowupPreviewStagingPolicyTest(unittest.TestCase):
    def setUp(self):
        self.event = {
            "name": "workflow_dispatch", "repository": REPO,
            "workflowRef": f"{REPO}/.github/workflows/checks.yml@refs/heads/main",
            "ref": "refs/heads/main",
        }
        self.approval = {"explicit": True, "number": 999999, "headSha": SHA}
        self.pull = {
            "number": self.approval["number"], "state": "open",
            "head": {"ref": HEAD, "sha": SHA, "repo": {"full_name": REPO}},
            "base": {"ref": BASE, "sha": BASE_SHA, "repo": {"full_name": REPO}},
        }

    def allowed(self, head=SHA, base=BASE_SHA):
        return POLICY["permitted"](self.event, self.approval, self.pull, head, base)

    def test_exact_approved_dispatch_only(self):
        self.assertTrue(self.allowed())
        for value in (None, False, "true", 1):
            with self.subTest(value=value):
                self.approval["explicit"] = value
                self.assertFalse(self.allowed())
        self.approval["explicit"] = True
        self.event["name"] = "pull_request"
        self.assertFalse(self.allowed())
        self.event["name"] = "workflow_dispatch"
        self.event["workflowRef"] = f"{REPO}/.github/workflows/checks.yml@refs/heads/{HEAD}"
        self.assertFalse(self.allowed())

    def test_rejects_forks_changed_pull_and_stale_refs(self):
        valid = copy.deepcopy(self.pull)
        for side in ("head", "base"):
            for key, value in (("sha", "9" * 40), ("ref", "main"), ("repo", {"full_name": "fork/Pointify"})):
                with self.subTest(side=side, key=key):
                    self.pull = copy.deepcopy(valid)
                    self.pull[side][key] = value
                    self.assertFalse(self.allowed())
        self.pull = valid
        self.assertFalse(self.allowed(head="9" * 40))
        self.assertFalse(self.allowed(base="9" * 40))
        self.pull["number"] += 1
        self.assertFalse(self.allowed())


if __name__ == "__main__":
    unittest.main()
