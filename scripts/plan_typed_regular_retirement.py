"""Unmounted read-only planner for a positively witnessed typed Regular retirement.

Callbacks must be the separately reviewed protected exact App receipt reader and
exact current-main/release inventory readers. The user event is not authority.
No network, writes, deletion, projection, adoption, dispatch or workflow entry.
"""
from copy import deepcopy
from dataclasses import dataclass
from hashlib import sha256
import json

from plan_typed_regular_gallery_event import ALIAS, HEX, STEM, COMMIT, _hash, _json, _matches
from stage_typed_regular_candidate import _need, _pairs, _read_events, _validate_prior, _names
from refresh_managed_public_cursor_library import _ledger_ids

FLAG = "POINTIFY_LIBRARY_TYPED_RETIREMENT_PLAN_ENABLED"


def decode_retired(raw):
    _need(type(raw) is str and raw.isascii() and 0 < len(raw) <= 768)
    wire = json.loads(raw, object_pairs_hook=_pairs)
    _need(type(wire) is dict and set(wire) == {"creatorAlias", "publicationId", "event"}
          and _json(wire).decode("ascii") == raw)
    alias, publication, event = wire["creatorAlias"], wire["publicationId"], wire["event"]
    _need(_matches(alias, ALIAS) and _matches(publication, ALIAS) and type(event) is dict
          and set(event) == {"schema", "kind", "wake", "revision", "fence", "visibility", "commitment"}
          and type(event["schema"]) is int and event["schema"] == 2
          and event["kind"] == "regular" and event["visibility"] == "retired"
          and event["commitment"] is None and type(event["revision"]) is int
          and 1 <= event["revision"] < 2 ** 53 and _matches(event["wake"], HEX)
          and _matches(event["fence"], HEX)
          and event["wake"] == _hash({"domain": "pointify-public-regular-event-v2",
                                      "creatorAlias": alias, "publicationId": publication}))
    return wire


def validate_retired_receipt(raw, receipt):
    wire = decode_retired(raw)
    _need(type(receipt) is dict and set(receipt) == {"schema", "kind", "locator", "event", "stem"}
          and type(receipt["schema"]) is int and receipt["schema"] == 2
          and receipt["kind"] == "retired-regular-event" and receipt["locator"] == wire["event"]["wake"]
          and _json(receipt["event"]) == _json(wire["event"]) and _matches(receipt["stem"], STEM))
    return wire, receipt["stem"]


@dataclass(frozen=True, repr=False)
class RetirementPlan:
    main_sha: str
    wake: str
    stem: str
    revision: int
    prior_revision: int
    creator_path: str
    release_id: int
    pair: tuple
    receipt_digest: str
    prior_digest: str


def plan_retirement(raw, read_receipt, read_baseline, read_asset, *, expected_main=None, enabled=False):
    """No write callbacks or returned mutations; a plan cannot authorize removal.

    read_baseline -> (current_main_sha, context, release_id, inventory), using exact current main
    and full fixed release inventory bracket; read_asset(release_id, name, id)
    returns the already public immutable asset bytes, never reconstructs content.
    Fresh proof and unchanged baseline must be repeated before future promotion.
    """
    _need(enabled is True and _matches(expected_main, COMMIT))
    decode_retired(raw)
    first = deepcopy(read_receipt())
    wire, stem = validate_retired_receipt(raw, first)
    baseline = deepcopy(read_baseline())
    observed_main, context, release_id, inventory = baseline
    _need(observed_main == expected_main)
    index, pages, creators, asset_body, event_body = context
    _need(type(index) is str and type(pages) is dict and type(creators) is dict
          and type(asset_body) is str and type(event_body) is str and type(release_id) is int
          and release_id > 0 and type(inventory) is dict and len(inventory) <= 512)
    ledger = _ledger_ids(asset_body, release_id, frozenset(pages))
    records = _read_events(event_body)
    _validate_prior(records, ledger, inventory, pages, creators, index)
    wake = wire["event"]["wake"]
    prior = records.get(wake)
    # Wake identifies an enrolled owner+slot, NOT an incarnation; stem derives
    # from the actual retired stable ID in the independently authenticated proof.
    _need(prior is not None and prior["stem"] == stem)
    old = prior["wire"]
    _need(old["creatorAlias"] == wire["creatorAlias"] and old["publicationId"] == wire["publicationId"]
          and old["event"]["kind"] == "regular" and old["event"]["visibility"] == "current"
          and old["event"]["wake"] == wake and old["event"]["revision"] < wire["event"]["revision"])
    path = prior["creatorPath"]
    _need(stem in pages and path in creators and all(stem not in page for key, page in creators.items() if key != path)
          and index.count("cursors/" + stem + ".md") == 2
          and creators[path].count("cursors/" + stem + ".md") == 2)
    pair = []
    for name, digest in zip(_names(stem), (prior["pngSha256"], prior["profileSha256"])):
        identity = ledger.get(name)
        _need(type(identity) is tuple and len(identity) == 3 and inventory.get(name) == identity
              and type(identity[0]) is int and identity[0] > 0 and type(identity[1]) is int
              and 0 < identity[1] <= 262_144 and identity[2] == digest)
        blob = read_asset(release_id, name, identity[0])
        _need(type(blob) is bytes and len(blob) == identity[1] and sha256(blob).hexdigest() == digest)
        pair.append((name, identity))
    _need(pair[0][1][0] != pair[1][1][0])
    _need(first == read_receipt() and baseline == read_baseline() and first == read_receipt())
    return RetirementPlan(expected_main, wake, stem, wire["event"]["revision"], old["event"]["revision"], path,
                          release_id, tuple(pair), _hash(first), _hash(prior))
