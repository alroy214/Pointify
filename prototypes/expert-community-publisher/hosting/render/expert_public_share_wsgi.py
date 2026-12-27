"""Default-off, unmounted exact public Expert share route composition.

Do not mount until independent source/runtime review and actual public Expert
ledger/detail reconciliation and recipient retrieval pass. No App token, new
permission, publication, retry, private media, or protected writer mutation.
"""
import json
import re
from threading import BoundedSemaphore
from time import monotonic

from expert_public_share_detail import render_exact_expert_detail
from expert_public_share_github import read_current_github_proof
from expert_public_share_projection import ROUTE, SourceWitness, _require, _source_stem
from expert_public_share_source import prove_current_share_link, read_current_expert_source
from firebase_gallery_catalog import Unavailable

SELECTOR = re.compile(re.escape(ROUTE) + r"/([a-f0-9]{64})/([a-f0-9]{64})(?:/([a-f0-9]{64}))?")
PUBLIC_DETAIL = "https://github.com/alroy214/Pointify/blob/main/docs/community-cursor-library/cursors/"
GITHUB_API = "https://api.github.com/repos/alroy214/Pointify/"
WALL_SECONDS = 45


def _key_denied():
    raise Unavailable()


def _remaining(deadline):
    remaining = deadline - monotonic()
    _require(remaining > 0)
    return remaining


def _new_anonymous_reader(deadline):
    # Existing PublicGithub implementation in this isolated backend. Supply no
    # historical env or secret loader; even accidental credential use fails.
    from gallery_event_review_receiver import PublicGithub
    client = PublicGithub(historical_env={}, load_key=_key_denied)
    original = client.open

    def bounded(request, *, timeout):
        _require(request.get_method() == "GET" and request.full_url.startswith(GITHUB_API)
                 and request.get_header("Authorization") is None)
        return original(request, timeout=min(timeout, _remaining(deadline)))

    client.open = bounded
    return client


def _reply(start, status, payload=None, *, location=None):
    body = b"" if payload is None else json.dumps(payload, separators=(",", ":")).encode("ascii")
    headers = [("Cache-Control", "no-store"), ("Content-Length", str(len(body))),
               ("X-Content-Type-Options", "nosniff"), ("Referrer-Policy", "no-referrer")]
    if payload is not None:
        headers.append(("Content-Type", "application/json"))
    if location is not None:
        headers.append(("Location", location))
    start(status, headers)
    return [body]


def make_expert_public_share_wsgi(db_factory=None, guest_read=None, *, enabled=False):
    """Trusted composition, intentionally not installed in render_wsgi.

    db_factory(deadline) must return the already approved bounded Preview
    catalog_snapshot Firestore reader; guest_read(id,deadline) must call the
    existing bounded installed anonymous client under the same deadline. Caller
    must not supply either from request data. Public issue GET and recipient GET
    both reprove source and fixed public release under one bounded request.
    """
    active = BoundedSemaphore(value=1)

    def app(env, start):
        unavailable = lambda: _reply(start, "404 Not Found", {"error": "unavailable"})
        if enabled is not True:
            return unavailable()
        path = env.get("PATH_INFO")
        selector = SELECTOR.fullmatch(path) if type(path) is str else None
        if selector is None:
            return unavailable()
        if env.get("REQUEST_METHOD") != "GET":
            return _reply(start, "405 Method Not Allowed", {"error": "method_not_allowed"})
        if (env.get("QUERY_STRING", "") != "" or env.get("CONTENT_LENGTH", "") not in ("", "0")
                or env.get("HTTP_AUTHORIZATION")):
            return unavailable()
        if not callable(db_factory) or not callable(guest_read):
            return unavailable()
        if not active.acquire(blocking=False):
            return _reply(start, "503 Service Unavailable", {"error": "unavailable"})
        try:
            publication_id, digest, expected_key = selector.groups()
            deadline = monotonic() + WALL_SECONDS
            observed = []

            def scoped_db():
                _remaining(deadline)
                db = db_factory(deadline)
                _require(db.catalog_snapshot is True and db.read_deadline is not None
                         and db.read_deadline <= deadline)
                return db

            def scoped_guest(ident):
                _remaining(deadline)
                _require(ident == publication_id)
                data = guest_read(ident, deadline)
                _remaining(deadline)
                return data

            def source(ident, sha):
                _remaining(deadline)
                _require(ident == publication_id and sha == digest)
                value = read_current_expert_source(scoped_db, scoped_guest, ident, sha, enabled=True)
                _remaining(deadline)
                if type(value) is SourceWitness:
                    observed.append(value)
                return value

            def public(witness):
                _remaining(deadline)
                result = read_current_github_proof(witness, lambda: _new_anonymous_reader(deadline),
                                                   render_exact_expert_detail, enabled=True)
                _remaining(deadline)
                return result

            link = prove_current_share_link(publication_id, digest, source, public,
                                            enabled=True, expected_key=expected_key)
            _remaining(deadline)
            if link is None or len(observed) != 2 or observed[0] != observed[1]:
                return unavailable()
            if expected_key is None:
                return _reply(start, "200 OK", {"url": link})
            # The recipient follows a verified current detail only after the
            # proof above. Direct copied GitHub URLs and public downloads cannot
            # be recalled; this resolver itself checks visibility on every GET.
            stem, _, _ = _source_stem(observed[-1])
            return _reply(start, "303 See Other", location=PUBLIC_DETAIL + stem + ".md")
        except Exception:
            return unavailable()
        finally:
            active.release()

    return app
