"""Review-only identity gate for the next exact unsigned Preview staging job.

This module is not invoked by a workflow. A trusted default-branch runner would
supply GitHub response objects and dedicated operator approval together.
"""
from collections.abc import Mapping
import re

REPOSITORY = "alroy214/Pointify"
HEAD = "integration/pointify-epic-followup-preview"
BASE = "integration/pointify-post-1020-preview"
# Signed Preview 1061's source; the final follow-up head must be separately approved.
BASE_SHA = "297b8ea7c00c82e93b5c9086f3bd2daa38c683a6"
COMMIT = re.compile(r"[0-9a-f]{40}")


def permitted(event, approval, pull, current_head, current_base):
    if not all(isinstance(v, Mapping) for v in (event, approval, pull)):
        return False
    if event != {
        "name": "workflow_dispatch",
        "repository": REPOSITORY,
        "workflowRef": f"{REPOSITORY}/.github/workflows/checks.yml@refs/heads/main",
        "ref": "refs/heads/main",
    }:
        return False
    number = approval.get("number")
    expected = approval.get("headSha")
    if (
        approval.get("explicit") is not True
        or type(number) is not int or number < 1
        or not isinstance(expected, str) or not COMMIT.fullmatch(expected)
        or expected == BASE_SHA
    ):
        return False
    if (
        type(pull.get("number")) is not int or pull["number"] != number
        or pull.get("state") != "open"
        or current_head != expected or current_base != BASE_SHA
    ):
        return False
    return (
        _matches_ref(pull.get("head"), HEAD, expected)
        and _matches_ref(pull.get("base"), BASE, BASE_SHA)
    )


def _matches_ref(record, ref, sha):
    if not isinstance(record, Mapping):
        return False
    repo = record.get("repo")
    return (
        isinstance(repo, Mapping) and repo.get("full_name") == REPOSITORY
        and record.get("ref") == ref and record.get("sha") == sha
    )
