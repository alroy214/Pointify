"""Unmounted create-only typed writer, normal staged review only.
The logical ledger is separate from asset-index schema1. No automatic adoption,
update, retirement, rollback/delete or main promotion. Partial orphan stops.
"""
from base64 import b64encode
from dataclasses import dataclass
from hashlib import sha256
from time import monotonic
from urllib.request import Request
import os
import json
import re

from github_cursor_library_candidate import MAX_FILES
from library_release_assets import LIBRARY_RELEASE, Unavailable
from plan_typed_regular_gallery_event import (
    decode_typed_event, validate_receipt, _hash, _json, _matches, _read_receipt, ALIAS, HEX, STEM, COMMIT,
    note_typed_phase, typed_failure_phase,
)
from library_release_assets import valid_github_job_bearer
from prepare_regular_gallery_workflow import _mint_job_token
from publish_github_gallery import GitHub
from refresh_managed_public_cursor_library import ManagedPublicRelease
from stage_event_cursor_library_workflow import EVENT_IDENTITY, AUDIENCE
from regular_render_gallery_preflight import _TOKEN
from current_regular_review_framing import post_current_review_raw
from refresh_managed_public_cursor_library import LEDGER, ManagedPublicCandidate, _ledger_ids, _ledger_text, _row_identity
from render_creator_github_files import LIBRARY_DIR
from selective_public_library_recovery import BROWSED

EVENT_LEDGER = "docs/community-cursor-event-index.json"
INDEX = f"{LIBRARY_DIR}/README.md"
MAX_EVENTS = 200
MAX_EVENT_LEDGER = 100_000
WRITE_FLAG = "POINTIFY_LIBRARY_TYPED_EVENT_WRITER_ENABLED"
REVIEW_FLAG = "POINTIFY_LIBRARY_TYPED_EVENT_REVIEW_ENABLED"
REVIEW_ENDPOINT = "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/gallery/current-regular-review"
WORKFLOW_PHASES = frozenset({"begun", "mutation_started", "prewrite_failed"})
# Independently reviewed exact existing public alias and creator route (#744).
BRIDGE_ALIAS = "ad0ba6aab6c0b3c0ce02e5294a93dab8"
BRIDGE_NAME = "pixel_otter_0260"


def _need(ok):
    if not ok:
        raise Unavailable()


def _pairs(items):
    result = dict(items)
    _need(len(result) == len(items))
    return result


def _creator_path(alias):
    _need(_matches(alias, ALIAS))
    handle = BRIDGE_NAME if alias == BRIDGE_ALIAS else "creator_" + alias
    return f"{LIBRARY_DIR}/creators/{handle}/README.md"


def _names(stem):
    return stem + ".png", stem + ".pointify"


def _read_events(body):
    if body is None:
        return {}
    _need(type(body) is str and len(body.encode("utf-8")) <= MAX_EVENT_LEDGER)
    value = json.loads(body, object_pairs_hook=_pairs)
    _need(type(value) is dict and set(value) == {"schema", "events"}
          and type(value["schema"]) is int and value["schema"] == 1 and type(value["events"]) is dict
          and len(value["events"]) <= MAX_EVENTS)
    seen = set()
    for wake, record in value["events"].items():
        _need(_matches(wake, HEX) and type(record) is dict and set(record) == {"wire", "stem", "pngSha256", "profileSha256", "creatorPath"}
              and _matches(record["stem"], STEM) and record["stem"] not in seen
              and _matches(record["pngSha256"], HEX) and _matches(record["profileSha256"], HEX))
        wire = decode_typed_event(_json(record["wire"]).decode("ascii"))
        _need(wire["event"]["wake"] == wake and record["creatorPath"] == _creator_path(wire["creatorAlias"]))
        seen.add(record["stem"])
    return value["events"]


def _event_text(records):
    body = _json({"schema": 1, "events": records}).decode("ascii") + "\n"
    _need(len(body.encode("ascii")) <= MAX_EVENT_LEDGER and _read_events(body) == records)
    return body


def _validate_prior(rows, ledger, inventory, pages, creators, index):
    browsed = set(BROWSED.findall(index))
    _need(browsed <= pages.keys() and all(inventory.get(name) == identity for name, identity in ledger.items()))
    _need(len({v[0] for v in inventory.values()}) == len(inventory))
    for stem in browsed:
        _need(all(name in inventory and LIBRARY_RELEASE + name in pages[stem] for name in _names(stem)))
    for row in rows.values():
        stem = row["stem"]
        png, profile = _names(stem)
        _need(stem in browsed and stem in pages and row["creatorPath"] in creators
              and stem in creators[row["creatorPath"]] and png in ledger and profile in ledger
              and ledger[png][2] == row["pngSha256"] and ledger[profile][2] == row["profileSha256"])


def _card(stem, title, *, prefix, owner_cell):
    png, profile = _names(stem)
    target = prefix + "cursors/" + stem + ".md"
    return "\n".join((f"| **[{title}]({target})** |", "| :---: |",
                       f'| <a href="{target}"><img src="{LIBRARY_RELEASE}{png}" alt="{title} cursor" width="47" height="47"></a> |',
                       "| " + owner_cell + " |", f"| [Download]({LIBRARY_RELEASE}{profile}) |"))


def _append_regular(text, table):
    head, tail = "\n## Regular\n", "\n## Expert\n"
    _need(type(text) is str and text.endswith("\n") and text.count(tail) == 1 and text.count(head) <= 1)
    if head not in text:
        before, after = text.split(tail)
        return before + head + "\n" + table + "\n" + tail + after
    before, regular = text.split(head)
    _need(tail in regular)
    regular, after = regular.split(tail)
    empty = "No cursors listed in this category yet."
    if regular.strip() == empty:
        regular = "\n"
    else:
        _need(empty not in regular or "<!-- pointify-reviewed-original-trio:start -->" in regular)
        _need(regular.endswith("\n"))
        if not regular.endswith("\n\n"):
            regular += "\n"
    return before + head + regular + table + "\n" + tail + after


@dataclass(frozen=True, repr=False)
class TypedCreate:
    record: dict
    payloads: dict
    files: dict
    asset_ledger: dict
    duplicate: bool = False


def plan_create(raw, receipt, context, inventory, release_id):
    """Authenticated exact receipt only, no I/O, no global source claim."""
    note_typed_phase("plan")
    wire = decode_typed_event(raw)
    metadata_bytes, png, profile = receipt
    meta = json.loads(metadata_bytes, object_pairs_hook=_pairs)
    stem, title, display, alias = (meta[k] for k in ("stem", "title", "creatorName", "creatorAlias"))
    _need(alias == wire["creatorAlias"] and _matches(stem, STEM))
    png_digest, profile_digest = sha256(png).hexdigest(), sha256(profile).hexdigest()
    _need(wire["event"]["commitment"] == _hash({"domain": "pointify-gallery-content-v2", "kind": "regular",
          "png": png_digest, "recipeOrProfile": profile_digest, "publicMetadata": _hash(meta)}))
    _need(validate_receipt(raw, {"schema": 2, "kind": "current-regular-event", "locator": wire["event"]["wake"],
          "event": wire["event"], "metadata": meta, "pngSha256": png_digest, "profileSha256": profile_digest,
          "pngBase64": b64encode(png).decode("ascii"), "profileBase64": b64encode(profile).decode("ascii")}) == receipt)
    note_typed_phase("plan")
    # Only after exact receipt commitment validation, derive the safe existing Markdown handle.
    display = display[1:]
    _need(type(title) is str and re.fullmatch(r"[A-Za-z ]{1,40}", title)
          and type(display) is str and re.fullmatch(r"[a-z][a-z0-9_]{2,63}", display))
    index, pages, creators, asset_body, event_body = context
    _need(type(asset_body) is str and type(pages) is dict and type(creators) is dict and type(inventory) is dict)
    ledger = _ledger_ids(asset_body, release_id, frozenset(pages))
    records = _read_events(event_body)
    _validate_prior(records, ledger, inventory, pages, creators, index)
    creator_path = _creator_path(alias)
    handle = creator_path.split("/")[-2]
    wake = wire["event"]["wake"]
    record = {"wire": wire, "stem": stem, "pngSha256": png_digest, "profileSha256": profile_digest,
              "creatorPath": creator_path}
    if wake in records:
        _need(records[wake] == record and inventory[stem + ".png"][1:] == (len(png), png_digest)
              and inventory[stem + ".pointify"][1:] == (len(profile), profile_digest))
        return TypedCreate(record, {}, {}, ledger, duplicate=True)
    png_name, profile_name = _names(stem)
    _need(len(records) < MAX_EVENTS and stem not in pages and stem not in index
          and all(stem not in page for page in creators.values())
          and not {png_name, profile_name} & (inventory.keys() | ledger.keys()))
    legacy = f"{LIBRARY_DIR}/creators/{display}/README.md"
    creator = creators.get(creator_path)
    if alias == BRIDGE_ALIAS:
        # Explicit verified historical bridge only: actual current name and original reviewed route.
        _need(display == BRIDGE_NAME and creator is not None and creator.startswith("# " + BRIDGE_NAME + "\n"))
    else:
        _need(legacy == creator_path or legacy not in creators)
        if creator is None:
            creator = f"# {display}\n\n[Back to the full gallery](../../README.md)\n\n## Expert\n\nNo cursors listed in this category yet.\n"
            _need(not any(row["creatorPath"] == creator_path for row in records.values()))
        else:
            _need(creator.startswith(f"# {display}\n") and any(row["creatorPath"] == creator_path for row in records.values()))
    detail = "\n\n".join((f"# {title}", "Type: Regular", f"[{display}](../creators/{handle}/)",
              f'<a href="{LIBRARY_RELEASE}{png_name}"><img src="{LIBRARY_RELEASE}{png_name}" alt="{title} cursor" width="260"></a>',
              f"[**Download image**]({LIBRARY_RELEASE}{png_name}) · [**Download cursor profile**]({LIBRARY_RELEASE}{profile_name})",
              "[Back to the cursor library](../README.md)")) + "\n"
    files = {f"{LIBRARY_DIR}/cursors/{s}.md": page for s, page in pages.items()}
    files[f"{LIBRARY_DIR}/cursors/{stem}.md"] = detail
    files[INDEX] = _append_regular(index, _card(stem, title, prefix="", owner_cell=f"[{display}](creators/{handle}/)"))
    # The existing strict parser expects the directory handle in the card's third row.
    files[creator_path] = _append_regular(creator, _card(stem, title, prefix="../../", owner_cell=chr(96) + handle + chr(96)))
    files[EVENT_LEDGER] = _event_text(records | {wake: record})
    _need(len(files) + 1 <= MAX_FILES)
    return TypedCreate(record, {png_name: png, profile_name: profile}, files, ledger)


class TypedEventCandidate(ManagedPublicCandidate):
    """One unique create-only exact-main review ref. No direct main or PR permission."""
    def __init__(self, client, main, wake):
        super().__init__(client, main, open_review=False)
        _need(_matches(wake, HEX))
        self.branch = "automation/community-typed-event-" + main + "-" + wake
        self.ref = "refs/heads/" + self.branch
        self.event_creator_path = None

    def _managed_path(self, path):
        return super()._managed_path(path) or path == EVENT_LEDGER or (type(path) is str and path == self.event_creator_path)

    def read_event_context(self):
        pages, creators, ledger = self.read_context()
        library, _, _ = self._baseline()
        docs = self._subtree(self._tree_for(self.main), "docs")
        entry = self._entries(docs).get(EVENT_LEDGER.rsplit("/", 1)[-1])
        result = self._text(library["README.md"]), pages, creators, ledger, self._text(entry) if entry else None
        self.assert_current_main()
        return result

    def preflight_create(self, paths):
        _need(self._staging_tip() is None)
        self.preflight(paths, ())

    def _publish_candidate(self, tip, commit):
        _need(tip is None and self._staging_tip() is None)
        super()._publish_candidate(tip, commit)


def stage_one_current(raw, *, read_current_receipt, candidate, release, before_mutation):
    """Independent authenticated receipt and fixed release; exactly two creates.
    Not mounted in any workflow. Never report staged review as publication success.
    A partial orphan or stale source requires separate review, no retry adoption.
    """
    note_typed_phase("event")
    wire = decode_typed_event(raw)
    _need(callable(before_mutation))
    note_typed_phase("receipt-transport")
    first = read_current_receipt()
    note_typed_phase("baseline")
    context = candidate.read_event_context()
    note_typed_phase("release-inventory")
    release_id = release.release_id()

    def observe():
        note_typed_phase("baseline")
        candidate.assert_current_main()
        note_typed_phase("release-inventory")
        _need(release.release_id() == release_id)
        rows = release.list_assets(release_id)
        inventory = dict(_row_identity(row) for row in rows.values())
        _need(inventory.keys() == rows.keys() and len(inventory) <= MAX_FILES * 2
              and len({v[0] for v in inventory.values()}) == len(inventory))
        return inventory

    inventory = observe()
    note_typed_phase("plan")
    plan = plan_create(raw, first, context, inventory, release_id)
    candidate.event_creator_path = plan.record["creatorPath"]

    def fresh():
        note_typed_phase("receipt-transport")
        current_receipt = read_current_receipt()
        note_typed_phase("fresh")
        _need(current_receipt == first)
        note_typed_phase("baseline")
        current_context = candidate.read_event_context()
        note_typed_phase("fresh")
        _need(current_context == context)
        current_inventory = observe()
        note_typed_phase("fresh")
        _need(current_inventory == inventory)

    fresh()
    if plan.duplicate:
        return None, "duplicate"  # Already recorded and confirmed on exact current main.
    note_typed_phase("preflight")
    _need(plan.record["wire"] == wire and len(plan.payloads) == 2)
    candidate.preflight_create(set(plan.files) | {LEDGER})
    for ordinal, (name, payload) in enumerate(sorted(plan.payloads.items())):
        fresh()
        note_typed_phase("upload-first" if ordinal == 0 else "upload-second")
        _need(name not in inventory and candidate._staging_tip() is None)
        if ordinal == 0:
            _need(before_mutation() is True)
            note_typed_phase("upload-first")
        got, identity = _row_identity(release.upload_asset(release_id, name, payload))
        _need(got == name and identity[1:] == (len(payload), sha256(payload).hexdigest())
              and identity[0] not in {row[0] for row in inventory.values()})
        inventory[name] = identity
    fresh()
    note_typed_phase("candidate-ref")
    files = dict(plan.files)
    files[LEDGER] = _ledger_text(release_id, plan.asset_ledger | {name: inventory[name] for name in plan.payloads})

    def before_update():
        fresh()
        note_typed_phase("candidate-ref")

    result = candidate.stage(files, (), (), before_update=before_update)
    _need(result is not None)
    return result, "staged-review"



def stage_from_workflow(env, *, before_mutation=None):
    """Default-off, unmounted entry point for future exact writer review.
    Uses only existing App OIDC identity and existing fixed release writer scope.
    Caller must explicitly install a separate reviewed protected job; no CLI entry.
    """
    note_typed_phase("identity")
    _need(callable(before_mutation) and env.get(WRITE_FLAG) == "1" and not env.get("POINTIFY_LIBRARY_WAKE")
          and all(env.get(k) == v for k, v in EVENT_IDENTITY.items()))
    raw, commit, github_token = env.get("POINTIFY_LIBRARY_EVENT"), env.get("GITHUB_SHA"), env.get("GH_TOKEN")
    note_typed_phase("event")
    wire = decode_typed_event(raw)
    note_typed_phase("identity")
    _need(_matches(commit, COMMIT) and env.get("GITHUB_WORKFLOW_SHA") == commit
          and valid_github_job_bearer(github_token))
    note_typed_phase("oidc")
    token = _mint_job_token(env, AUDIENCE)
    candidate = TypedEventCandidate(GitHub(github_token, commit), commit, wire["event"]["wake"])
    return stage_one_current(raw, read_current_receipt=lambda: _read_receipt(raw, token),
                             candidate=candidate, release=ManagedPublicRelease(github_token),
                             before_mutation=before_mutation)


def _review_check(ok, label):
    if not ok:
        # Fixed protocol category only; never log response content, header values or bearer.
        print("Pointify review response rejected (" + label + ").", flush=True)
        raise Unavailable()


def _post_current_review(token, body, request):
    if request is None:
        try:
            result_bytes = post_current_review_raw(token, body)
        except Exception:
            print("Pointify review response rejected (transport).", flush=True)
            raise Unavailable() from None
        return _decode_review_response(result_bytes)
    open_request = request
    req = Request(REVIEW_ENDPOINT, method="POST", data=body, headers={
        "Authorization":"Bearer "+token, "Content-Type":"application/json",
        "Accept":"application/json", "Cache-Control":"no-store",
    })
    try:
        with open_request(req, timeout=240) as reply:
            _review_check(reply.status == 200 and reply.geturl() == REVIEW_ENDPOINT, "status-url")
            _review_check(reply.headers.get_content_type() == "application/json", "media-type")
            _review_check(not reply.headers.get_all("Content-Encoding"), "content-encoding")
            lengths = reply.headers.get_all("Content-Length", [])
            encodings = reply.headers.get_all("Transfer-Encoding", [])
            # Injected decoded responses keep the fixed-length contract.
            # Only the production raw TLS path proves complete chunk framing.
            if encodings:
                _review_check(not lengths, "ambiguous-framing")
                _review_check(len(encodings) == 1 and encodings[0].strip().lower() == "chunked",
                              "unsupported-transfer-encoding")
                _review_check(False, "chunked-framing")
            _review_check(len(lengths) == 1, "content-length-count")
            _review_check(re.fullmatch(r"[1-9][0-9]{0,2}", lengths[0])
                          and int(lengths[0]) <= 256, "content-length-invalid")
            limit = int(lengths[0])
            result_bytes = reply.read(limit + 1)
            # read(1) observes decoded response exhaustion, not raw socket EOF.
            _review_check(type(result_bytes) is bytes and len(result_bytes) == limit
                          and not reply.read(1), "body-size")
    except Unavailable:
        raise
    except Exception:
        print("Pointify review response rejected (transport).", flush=True)
        raise Unavailable() from None
    return _decode_review_response(result_bytes)


def _decode_review_response(result_bytes):
    try:
        return json.loads(result_bytes, object_pairs_hook=_pairs)
    except Exception:
        print("Pointify review response rejected (json).", flush=True)
        raise Unavailable() from None


def request_exact_phase(env, raw, phase, *, mint=_mint_job_token, request=None):
    """One protected exact-run disposition; no new permission or endpoint."""
    _need(env.get(WRITE_FLAG) == "1" and env.get(REVIEW_FLAG) == "1" and not env.get("POINTIFY_LIBRARY_WAKE")
          and all(env.get(k) == v for k, v in EVENT_IDENTITY.items()))
    source, run_id = env.get("GITHUB_SHA"), env.get("GITHUB_RUN_ID")
    _need(_matches(source, COMMIT) and source == env.get("GITHUB_WORKFLOW_SHA")
          and type(run_id) is str and re.fullmatch(r"[1-9][0-9]{0,19}", run_id)
          and type(phase) is str and phase in WORKFLOW_PHASES and raw == env.get("POINTIFY_LIBRARY_EVENT"))
    wire = decode_typed_event(raw)
    token = mint(env, AUDIENCE)
    _need(type(token) is str and 1 <= len(token) <= 8192 and _TOKEN.fullmatch(token))
    body = _json({"wire": wire, "source": source, "runId": run_id, "phase": phase})
    _need(1 <= len(body) <= 1100)
    result = _post_current_review(token, body, request)
    _review_check(type(result) is dict and result == {"status": "recorded"}, "schema")
    return True


def request_exact_review(env, raw, commit, *, mint=_mint_job_token, request=None):
    """Request one ordinary review; neither approval nor publication success."""
    _need(env.get(WRITE_FLAG) == "1" and env.get(REVIEW_FLAG) == "1" and not env.get("POINTIFY_LIBRARY_WAKE")
          and all(env.get(k) == v for k, v in EVENT_IDENTITY.items()))
    source, run_id = env.get("GITHUB_SHA"), env.get("GITHUB_RUN_ID")
    _need(_matches(source, COMMIT) and source == env.get("GITHUB_WORKFLOW_SHA")
          and _matches(commit, COMMIT) and commit != source and type(run_id) is str
          and re.fullmatch(r"[1-9][0-9]{0,19}", run_id) and raw == env.get("POINTIFY_LIBRARY_EVENT"))
    wire = decode_typed_event(raw)
    token = mint(env, AUDIENCE)
    _need(type(token) is str and 1 <= len(token) <= 8192 and _TOKEN.fullmatch(token))
    body = _json({"wire":wire,"source":source,"commit":commit,"runId":run_id})
    _need(1 <= len(body) <= 1100)
    result = _post_current_review(token, body, request)
    _review_check(type(result) is dict and set(result)=={"status","number"} and result["status"]=="review_created"
                  and type(result["number"]) is int and result["number"]>0, "schema")
    return result["number"]


def stage_and_request_review(env, *, stage=stage_from_workflow, review=request_exact_review, phase=request_exact_phase):
    # Validate BOTH explicit gates and trusted run before any asset creation.
    note_typed_phase("identity")
    _need(env.get(WRITE_FLAG)=="1" and env.get(REVIEW_FLAG)=="1" and not env.get("POINTIFY_LIBRARY_WAKE")
          and all(env.get(k)==v for k,v in EVENT_IDENTITY.items()) and _matches(env.get("GITHUB_SHA"), COMMIT)
          and env.get("GITHUB_WORKFLOW_SHA")==env.get("GITHUB_SHA") and type(env.get("GITHUB_RUN_ID")) is str
          and re.fullmatch(r"[1-9][0-9]{0,19}", env["GITHUB_RUN_ID"]))
    raw=env.get("POINTIFY_LIBRARY_EVENT")
    note_typed_phase("event")
    decode_typed_event(raw)
    note_typed_phase("handshake-begin")
    _need(phase(env, raw, "begun") is True)
    mutation_attempted = mutation_granted = False

    def authorize_mutation():
        nonlocal mutation_attempted, mutation_granted
        _need(not mutation_attempted)
        # Permanently close the prewrite-failure path before attempting the barrier.
        # An uncertain response is not authority to write or to retry the barrier.
        mutation_attempted = True
        note_typed_phase("handshake-mutation")
        _need(phase(env, raw, "mutation_started") is True)
        mutation_granted = True
        return True

    try:
        commit, state = stage(env, before_mutation=authorize_mutation)
        if state == "duplicate":
            _need(commit is None and not mutation_attempted)
            return None
        note_typed_phase("candidate-ref")
        _need(mutation_granted and state == "staged-review" and _matches(commit, COMMIT)
              and commit != env["GITHUB_SHA"])
    except Exception:
        if not mutation_attempted:
            failure = typed_failure_phase()
            try:
                note_typed_phase("handshake-failure")
                _need(phase(env, raw, "prewrite_failed") is True)
                print("Pointify exact prewrite failure disposition recorded.", flush=True)
            except Exception:
                print("Pointify exact prewrite failure disposition unconfirmed.", flush=True)
            finally:
                note_typed_phase(failure)
        raise
    # A rejected review is a failed handoff, never a success or a reason to restage.
    note_typed_phase("review")
    number=review(env,raw,commit)
    _need(type(number) is int and number>0)
    return number


if __name__ == "__main__":
    try:
        number=stage_and_request_review(os.environ)
    except Exception:
        raise SystemExit("Pointify current event stage/review stopped (" + typed_failure_phase() + "); no main update was attempted.") from None
    print("Current event already exact on main." if number is None else f"Created ordinary gallery review #{number}; not yet published.")
