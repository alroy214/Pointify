"""Opt-in HTTPS adapter for trusted Preview visibility middleware. No global mount."""
import json
import re

from account_visibility_transport import ROUTE, _reply
from preview_native_visibility_function import PreviewNativeVisibilityFunction
from vector_account_visibility import VisibilityUnavailable

CHALLENGE_ROUTE = ROUTE + "/challenge"
ISSUE_ROUTE = ROUTE + "/issue"
_BEARER = re.compile(r"Bearer ([A-Za-z0-9._-]{1,8192})")
_NONCE_OR_TICKET = re.compile(r"[A-Za-z0-9_-]{43}")
_EVIDENCE = re.compile(r"[A-Za-z0-9_-]{1,8192}")
_REVISION = re.compile(r"0|[1-9][0-9]{0,18}")
_LENGTH = re.compile(r"[1-9][0-9]{0,3}")


def _unique(pairs):
    out = {}
    for key, value in pairs:
        if key in out:
            raise ValueError("duplicate JSON field")
        out[key] = value
    return out


class PreviewVisibilityNativeIngress:
    def __init__(self, service=None, *, enabled=False, trusted_https=None):
        # The composition root's trusted proxy adapter must attest TLS independently.
        # Never infer it from a raw forwarded header or a client-supplied header.
        self._service = service if (enabled is True and type(service) is PreviewNativeVisibilityFunction
                                    and callable(trusted_https)) else None
        self._trusted_https = trusted_https

    def __call__(self, env, start):
        path = env.get("PATH_INFO")
        if path not in (ROUTE, CHALLENGE_ROUTE, ISSUE_ROUTE):
            return _reply(start, "404 Not Found", {"error":"not_found"})
        if self._service is None:
            return _reply(start, "503 Service Unavailable", {"error":"visibility_unavailable"})
        try:
            if self._trusted_https(env) is not True:
                raise PermissionError
            if path == ROUTE:
                return self._service(env, start)
            if env.get("REQUEST_METHOD") != "POST":
                return _reply(start, "405 Method Not Allowed", {"error":"invalid_method"})
            header = env.get("HTTP_AUTHORIZATION", "")
            bearer = _BEARER.fullmatch(header) if type(header) is str else None
            if bearer is None:
                raise PermissionError
            if (env.get("QUERY_STRING") or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING")
                    or env.get("HTTP_X_POINTIFY_APP_PROOF")
                    or env.get("CONTENT_TYPE") not in ("application/json", "application/json; charset=utf-8")):
                raise ValueError
            length = env.get("CONTENT_LENGTH", "")
            ceiling = 256 if path == CHALLENGE_ROUTE else 8448
            if type(length) is not str or not _LENGTH.fullmatch(length) or int(length) > ceiling:
                raise ValueError
            raw = env["wsgi.input"].read(int(length))
            if len(raw) != int(length):
                raise ValueError
            fields = json.loads(raw.decode("ascii"), object_pairs_hook=_unique)
            expected = {"action", "expectedRevision"}
            if path == ISSUE_ROUTE:
                expected |= {"challenge", "evidence"}
            if type(fields) is not dict or fields.keys() != expected:
                raise ValueError
            action, revision = fields["action"], fields["expectedRevision"]
            if not ((action == "review" and revision is None)
                    or (action in ("hide", "restore") and type(revision) is str
                        and _REVISION.fullmatch(revision) and int(revision) < 2**63 - 1)):
                raise ValueError
            args = dict(bearer=bearer.group(1), action=action, revision=revision)
            if path == CHALLENGE_ROUTE:
                name, token = "challenge", self._service.challenge(**args)
            else:
                nonce, evidence = fields["challenge"], fields["evidence"]
                if (type(nonce) is not str or not _NONCE_OR_TICKET.fullmatch(nonce)
                        or type(evidence) is not str or not _EVIDENCE.fullmatch(evidence)):
                    raise ValueError
                # #188 consumes the already reserved server nonce before provider verification;
                # its original transaction still consumes the issued ticket and updates visibility.
                name, token = "ticket", self._service.issue(**args, challenge=nonce, evidence=evidence)
            if type(token) is not str or not _NONCE_OR_TICKET.fullmatch(token):
                raise VisibilityUnavailable
            return _reply(start, "200 OK", {name:token})
        except PermissionError:
            return _reply(start, "403 Forbidden", {"error":"verification_required"})
        except (ValueError, TypeError, UnicodeError, KeyError, RecursionError):
            return _reply(start, "400 Bad Request", {"error":"invalid_request"})
        except Exception:
            return _reply(start, "503 Service Unavailable", {"error":"visibility_unavailable"})
