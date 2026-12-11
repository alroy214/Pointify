#!/usr/bin/env python3
"""Runner-only verifier for a protected Preview owner acceptance receipt."""
import json
import re
import sys
import unittest
import urllib.parse
import urllib.request
from pathlib import Path

RENDER = "https://pointify-expert-preview-backup.onrender.com"
AUTH = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword"
OUTCOMES = {"provider_timeout", "provider_unavailable", "lease_expired"}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request_json(url, payload=None, token=None, limit=16_384):
    request = urllib.request.Request(url, data=payload, headers={"Accept": "application/json"})
    if token:
        request.add_header("Authorization", "Bearer " + token)
    if payload:
        request.add_header("Content-Type", "application/json")
    with urllib.request.build_opener(NoRedirect()).open(request, timeout=20) as response:
        data = response.read(limit + 1)
        if len(data) > limit or response.headers.get_content_type() != "application/json":
            raise ValueError("Invalid protected response")
    return json.loads(data)


def verify_route(expected, proof, receipt):
    if set(receipt) != {"jobId", "provider", "renderer", "generation", "reviewSha256", "priorPrimaryOutcome"}:
        return False
    if receipt["jobId"] != proof["job"] or receipt["reviewSha256"] != proof["sha256"]:
        return False
    if type(receipt["generation"]) is not int:
        return False
    actual = receipt["provider"], receipt["renderer"], receipt["generation"]
    prior = receipt["priorPrimaryOutcome"]
    if expected == "primary":
        return actual == ("primary", "vercel", 1) and prior is None
    if expected == "backup":
        return actual == ("backup", "render", 1) and prior is None
    if expected == "failover":
        return actual == ("backup", "render", 2) and isinstance(prior, str) and prior in OUTCOMES
    return False


def scoped_token(account, uid, config_file):
    if set(account) != {"email", "password"} or not all(isinstance(v, str) and v for v in account.values()):
        raise ValueError("invalid scoped account")
    config = json.loads(Path(config_file).read_text())
    api_key = config["apiKey"]
    if config["projectId"] != "pointify-community-preview" or not re.fullmatch(r"AIza[A-Za-z0-9_-]{35}", api_key):
        raise ValueError("wrong Firebase project")
    auth = request_json(
        AUTH + "?" + urllib.parse.urlencode({"key": api_key}),
        json.dumps({**account, "returnSecureToken": True}).encode(),
    )
    token = auth.get("idToken")
    if auth.get("localId") != uid or not isinstance(token, str) or not re.fullmatch(r"[A-Za-z0-9._-]{16,8192}", token):
        raise ValueError("wrong Firebase account")
    return token


def get_receipt(job, token):
    if not re.fullmatch("[0-9a-f]{64}", job):
        raise ValueError("invalid receipt identifier")
    return request_json(f"{RENDER}/api/expert/v2/jobs/{job}/acceptance-receipt", token=token, limit=2_048)


def preflight(uid, config_file, canary):
    secret_data = sys.stdin.buffer.read(4_097)
    if len(secret_data) > 4_096:
        raise ValueError("oversized account")
    token = scoped_token(json.loads(secret_data), uid, config_file)
    receipt = get_receipt(canary, token)
    digest = receipt.get("reviewSha256")
    if not isinstance(digest, str) or not re.fullmatch("[0-9a-f]{64}", digest):
        raise ValueError("invalid canary receipt digest")
    proof = {"job": canary, "sha256": digest}
    if not any(verify_route(mode, proof, receipt) for mode in ("primary", "backup", "failover")):
        raise ValueError("trusted canary receipt is not supported")
    print("Protected live provider verification is available before any Android writes.")


def run(expected, uid, config_file):
    content = sys.stdin.buffer.read(8_193)
    if len(content) > 8_192:
        raise ValueError("oversized evidence")
    secret_data, raw_proof = content.split(b"\0")
    proof = json.loads(raw_proof)
    if set(proof) != {"job", "asset", "sha256"} or not all(
        isinstance(v, str) and re.fullmatch("[0-9a-f]{64}", v) for v in proof.values()
    ):
        raise ValueError("invalid evidence")
    token = scoped_token(json.loads(secret_data), uid, config_file)
    receipt = get_receipt(proof["job"], token)
    if not verify_route(expected, proof, receipt):
        raise ValueError("trusted receipt did not prove selected assertion")
    print(f"Live Preview: Android guest GIF matches reviewed digest; actual {expected} route independently verified.")


class RouteTests(unittest.TestCase):
    def test_routes_are_not_interchangeable(self):
        proof = {"job": "a" * 64, "sha256": "b" * 64}
        for mode, provider, renderer, generation, prior in (
            ("primary", "primary", "vercel", 1, None),
            ("backup", "backup", "render", 1, None),
            ("failover", "backup", "render", 2, "lease_expired"),
        ):
            valid = dict(jobId=proof["job"], reviewSha256=proof["sha256"], provider=provider,
                         renderer=renderer, generation=generation, priorPrimaryOutcome=prior)
            for expected in ("primary", "backup", "failover"):
                self.assertEqual(verify_route(expected, proof, valid), mode == expected)
            self.assertFalse(verify_route(mode, proof, {**valid, "reviewSha256": "e" * 64}))
            self.assertFalse(verify_route(mode, proof, {**valid, "jobId": "f" * 64}))
        self.assertFalse(verify_route("failover", proof, {**valid, "priorPrimaryOutcome": None}))
        self.assertFalse(verify_route("failover", proof, {**valid, "priorPrimaryOutcome": "client_override"}))


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]])
    else:
        try:
            if sys.argv[1:2] == ["--preflight"]:
                preflight(*sys.argv[2:])
            else:
                run(*sys.argv[1:])
        except Exception:
            # Neither URLs, receipt or identity metadata nor credentials belong in public logs.
            raise SystemExit("No trusted live provider receipt matched this Android publication; acceptance failed") from None
