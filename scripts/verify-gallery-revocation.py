#!/usr/bin/env python3
"""Probe only explicitly supplied disposable fixtures, never production catalog data."""

import argparse
import hashlib
import json
import re
import urllib.error
import urllib.parse
import urllib.request


RETIRED = frozenset({404, 410})
LOCATIONS = ("preview", "github_image", "download")
REMOTE_HOSTS = {
    "preview": {"github.com"},
    "github_image": {"camo.githubusercontent.com"},
    "download": {"github.com"},
}
REDIRECT_HOSTS = {"github.com", "release-assets.githubusercontent.com",
                  "objects.githubusercontent.com", "github-releases.githubusercontent.com"}
MAX_BYTES = 1_048_576


class ProofFailed(Exception):
    """A negative or ambiguous result cannot certify revocation."""


def check_url(url, hosts):
    parsed = urllib.parse.urlsplit(url)
    if (parsed.scheme != "https" or parsed.hostname not in hosts
            or parsed.username or parsed.password or parsed.port is not None
            or not parsed.path or parsed.fragment):
        raise ProofFailed()


class GitHubRedirect(urllib.request.HTTPRedirectHandler):
    max_redirections = 3

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        check_url(newurl, REDIRECT_HOSTS if req.type == "https"
                  and req.host in REDIRECT_HOSTS else {"camo.githubusercontent.com"})
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def read_url(url):
    # A new anonymous request for the original URL (not a cache-busting variant).
    # Do not send credentials, cookies, or a conditional request.
    try:
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), GitHubRedirect())
        with opener.open(urllib.request.Request(url), timeout=10) as reply:
            body = reply.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                raise ProofFailed()
            return reply.status, hashlib.sha256(body).hexdigest()
    except urllib.error.HTTPError as error:
        with error:
            body = error.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                raise ProofFailed()
            return error.code, hashlib.sha256(body).hexdigest()
    except OSError as error:
        raise ProofFailed() from error


def verify(phase, fixture, fetch=read_url):
    if phase not in {"published", "hidden", "deleted"} or not isinstance(fixture, dict):
        raise ProofFailed()
    if set(fixture) != set(LOCATIONS):
        raise ProofFailed()
    seen_urls = set()
    checks = []
    for location in LOCATIONS:
        item = fixture[location]
        if not isinstance(item, dict) or set(item) != {"url", "sha256"}:
            raise ProofFailed()
        url, expected = item["url"], item["sha256"]
        if (not isinstance(url, str) or not isinstance(expected, str)
                or not re.fullmatch(r"[0-9a-f]{64}", expected)):
            raise ProofFailed()
        check_url(url, REMOTE_HOSTS[location])
        parsed = urllib.parse.urlsplit(url)
        if (parsed.query or url in seen_urls or
                (parsed.hostname == "github.com" and not re.fullmatch(
                    r"/alroy214/Pointify/releases/download/community-gallery-revocation-[a-z0-9-]+/[a-zA-Z0-9._-]+",
                    parsed.path,
                ))):
            raise ProofFailed()
        seen_urls.add(url)
        if location == "github_image":
            match = re.fullmatch(r"/[a-f0-9]{40,64}/([a-f0-9]+)", parsed.path)
            preview = fixture["preview"]
            if (not match or match[1] != preview["url"].encode().hex()
                    or expected != preview["sha256"]):
                raise ProofFailed()
        checks.append((location, url, expected))
    for location, url, expected in checks:
        status, actual = fetch(url)
        if phase == "published":
            if status != 200 or actual != expected:
                raise ProofFailed(location)
        elif status not in RETIRED or actual == expected:
            raise ProofFailed(location)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=("published", "hidden", "deleted"))
    parser.add_argument("fixture", help="Local manifest for a disposable synthetic test release")
    args = parser.parse_args()
    try:
        with open(args.fixture, encoding="utf-8") as manifest:
            fixture = json.load(manifest)
        verify(args.phase, fixture)
    except (OSError, TypeError, ValueError, ProofFailed) as error:
        label = str(error) if isinstance(error, ProofFailed) and str(error) in LOCATIONS else None
        print(f"Gallery proof failed ({label or 'invalid or unavailable result'}).")
        return 1
    print(f"All three anonymous URLs matched expected {args.phase} behavior.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
