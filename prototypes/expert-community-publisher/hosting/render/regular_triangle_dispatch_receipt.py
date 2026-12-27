"""Inert one-shot Triangle dispatch receipt adapter; never mounted or run here.

The only accepted response is the exact versioned GitHub dispatch 200 containing
its new run ID and canonical URLs. No callback can bind the run; a separately
reviewed internal evidence producer and the existing exact App OIDC are still
required. The original durable row, normal sender and review routes are unchanged.
"""
from contextlib import contextmanager
from hashlib import sha256
import json
import re
from urllib.request import ProxyHandler, build_opener

import gallery_event_app_sender as sender
import gallery_event_review_receiver as receiver
import regular_downstream_outcome as original
import regular_triangle_continuation_contract as contract
from regular_triangle_dispatch_framing import MAX_BODY, parse_complete_http_response
from regular_event_v2_adapter import RegularEvent
from regular_gallery_dispatch import _NoRedirect

API_VERSION = "2026-03-10"
MAX_RECEIPT = MAX_BODY


def _need(ok):
    if not ok:
        raise ValueError("triangle-dispatch-unavailable")


def _canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def _pairs(items):
    result = dict(items)
    _need(len(result) == len(items))
    return result


def _identity(run):
    identity = contract.RunIdentity(run, contract.SOURCE, contract.ACTOR,
                                    contract.WORKFLOW, "1", contract.WIRE_KEY,
                                    contract._claim_id())
    contract._identity(identity)
    return identity


def _receipt(response, raw):
    # The urllib client already enforces TLS and does not follow redirects.
    # Accept only one bounded unencoded, complete fixed-length JSON response.
    _need(response.geturl() == sender.DISPATCH and type(response.status) is int
          and response.status == 200)
    headers = response.headers
    types = headers.get_all("Content-Type", [])
    lengths = headers.get_all("Content-Length", [])
    _need(len(types) == 1 and types[0].lower() in
          ("application/json", "application/json; charset=utf-8")
          and len(lengths) == 1 and re.fullmatch(r"[1-9][0-9]{0,3}", lengths[0]) is not None
          and int(lengths[0]) <= MAX_RECEIPT
          and not headers.get_all("Transfer-Encoding", [])
          and not headers.get_all("Content-Encoding", []))
    length = int(lengths[0])
    body = response.read(length + 1)
    _need(type(body) is bytes and len(body) == length and response.read(1) == b"")
    return _binding_from_body(body, raw)


def _receipt_from_complete_wire(data, raw, *, received_url, clean_eof=False):
    """Inert seam for a future reviewed fixed-host TLS transport only.

    Not used by dispatch_once: the deployed-style urllib path still rejects
    chunked/close-delimited input because it cannot prove raw framing.
    No actual transport, caller-supplied endpoint, or callback binding here.
    """
    _need(received_url == sender.DISPATCH)
    return _binding_from_body(parse_complete_http_response(data, clean_eof=clean_eof), raw)


def _binding_from_body(body, raw):
    _need(type(body) is bytes and 0 < len(body) <= MAX_RECEIPT)
    value = json.loads(body.decode("utf-8"), object_pairs_hook=_pairs)
    _need(type(value) is dict and set(value) == {"workflow_run_id", "run_url", "html_url"}
          and type(value["workflow_run_id"]) is int)
    run = str(value["workflow_run_id"])
    identity = _identity(run)
    tail = "/repos/" + sender.REPOSITORY + "/actions/runs/" + run
    _need(value["run_url"] == sender.API + tail
          and value["html_url"] == "https://github.com/" + sender.REPOSITORY + "/actions/runs/" + run)
    _need(original._key(raw) == contract.WIRE_KEY)
    digest = sha256(_canonical({"apiVersion": API_VERSION, "endpoint": sender.DISPATCH,
        "source": contract.SOURCE, "wireHash": contract.WIRE_KEY, "claimId": contract._claim_id(),
        "request": {"ref": "main", "inputs": {"event": raw}}, "response": value})).hexdigest()
    return contract.DispatchEvidence(identity, digest, True)


def dispatch_once(db, event, admission, *, enabled=False, open_request=None, load_key=None,
                  clock=None):
    """Trusted internal one-shot caller; default off and no production mount.

    After a confirmed CAS claim, dispatch once using the existing scoped App
    sender. Any uncertain response or bind leaves the opportunity consumed.
    No returned value implies publication or a grant to mutate public objects.
    """
    try:
        _need(enabled is True and type(event) is RegularEvent and original.triangle_exact_event(event))
        raw = event.dispatch_inputs()["event"]
        _need(original._key(raw) == contract.WIRE_KEY)
        # The claim transaction re-proves the exact current native receipt and
        # immutable old row before any App key read, token issue, or network.
        _need(contract.claim(db, raw, admission, enabled=True) is True)
        transport = open_request or build_opener(ProxyHandler({}), _NoRedirect()).open
        installation_started = False
        dispatch_started = False
        binding = None

        @contextmanager
        def guarded_post(request, timeout):
            nonlocal installation_started, dispatch_started, binding
            headers = {k.lower(): v for k, v in request.header_items()}
            _need(timeout == 4 and request.get_method() == "POST"
                  and headers.get("x-github-api-version") == API_VERSION)
            if request.full_url == sender.INSTALL:
                _need(not installation_started and not dispatch_started)
                _need(json.loads(request.data, object_pairs_hook=_pairs) ==
                      {"repository_ids": [sender.REPO_ID], "permissions": {"actions": "write"}})
                installation_started = True
                with transport(request, timeout=timeout) as response:
                    yield response
                return
            _need(request.full_url == sender.DISPATCH and installation_started and not dispatch_started)
            _need(json.loads(request.data, object_pairs_hook=_pairs) ==
                  {"ref": "main", "inputs": {"event": raw}})
            # Mark attempted before opening the network; never send twice.
            dispatch_started = True
            with transport(request, timeout=timeout) as response:
                binding = _receipt(response, raw)
                yield response

        options = {"open_request": guarded_post, "load_key": load_key, "exact_regular": True}
        if clock is not None:
            options["clock"] = clock
        send = sender.make_gallery_event_sender(**options)
        _need(send(event) is True and dispatch_started and binding is not None)
        return contract.bind(db, raw, binding, enabled=True) is True
    except Exception:
        # No credentials, response data, owner identifiers, raw exception or
        # retry/reclaim escape this deliberately finite outcome.
        return False


def admit_begin_callback(db, env, jwks, *, enabled=False):
    """Unmounted exact begun gate; early/unbound or wrong-run callbacks fail closed.

    This uses the actual existing parser and App OIDC verifier. No callback
    supplies a dispatch receipt or ID to bind. Matching the bound ID happens
    in the companion CAS, not a separate stale lookup. No polling/race retry.
    The remaining phase/review routing is intentionally not implemented here.
    """
    try:
        _need(enabled is True and env.get("PATH_INFO") == receiver.ROUTE)
        value, raw = receiver._request(env)
        _need(value.get("phase") == "begun" and value["source"] == contract.SOURCE
              and original._key(raw) == contract.WIRE_KEY)
        identity = _identity(value["runId"])
        _need(receiver._verify(env.get("HTTP_AUTHORIZATION"), jwks,
              audience=receiver.EVENT_WRITER_AUDIENCE, required=receiver._claims(value),
              allow_github_x5t=True))
        return contract.record_phase(db, raw, identity, "begun", enabled=True) is True
    except Exception:
        return False
