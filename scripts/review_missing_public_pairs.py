"""Pure, read-only reconciliation proposal; no transport, staging or writer.

Inputs are detached results of future authenticated, bounded discovery and exact
per-target proof adapters, not arbitrary workflow input. Shape checks here are
not authentication or a substitute for source visibility/generation/erasure,
canonical byte verification, guest brackets, or GitHub inventory observation.
Never consume this report as mutation authority; a writer must re-prove targets.
No title, account UID, internal source ID, binary payload, or token is accepted.
"""
import re

HEX = re.compile(r"[a-f0-9]{64}")
PUBLIC_ID = re.compile(r"(?:[a-f0-9]{32}|[a-f0-9]{64})")
ALIAS = re.compile(r"[a-f0-9]{32}")
COMMIT = re.compile(r"[a-f0-9]{40}")
STEM = re.compile(r"cursor-[a-f0-9]{64}")
ASSET = re.compile(r"cursor-[a-f0-9]{64}[.](?:png|pointify)")
KINDS = frozenset(("native-regular", "legacy-regular", "expert"))
MAX_PAIRS = 80
MAX_FILE = 2_000_000
MAX_BATCH = 4


class ReconciliationUnavailable(ValueError):
    def __init__(self):
        super().__init__("reconciliation-unavailable")


def _require(ok):
    if not ok:
        raise ReconciliationUnavailable()


def _shape(value, keys):
    _require(type(value) is dict and set(value) == set(keys))


def _match(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def _int(value, maximum):
    return type(value) is int and 1 <= value <= maximum


def _key(row):
    _require(type(row["type"]) is str and row["type"] in KINDS
             and _match(row["creatorAlias"], ALIAS) and _match(row["publicId"], PUBLIC_ID))
    return row["creatorAlias"], row["type"], row["publicId"]


def _discovery(d):
    _shape(d, ("schema", "kind", "complete", "revision", "rows", "unresolvedCount"))
    _require(type(d["schema"]) is int and d["schema"] == 1
             and d["kind"] == "public-candidates" and d["complete"] is True
             and _match(d["revision"], HEX) and type(d["rows"]) is list
             and type(d["unresolvedCount"]) is int and 0 <= d["unresolvedCount"] <= MAX_PAIRS
             and len(d["rows"]) + d["unresolvedCount"] <= MAX_PAIRS)
    keys = []
    for row in d["rows"]:
        _shape(row, ("type", "creatorAlias", "publicId"))
        keys.append(_key(row))
    _require(keys == sorted(set(keys)) and len({k[2] for k in keys}) == len(keys))
    return tuple(keys)


def _proofs(batches, keys, revision):
    _require(type(batches) is list and len(batches) <= MAX_PAIRS)
    results, stems = {}, set()
    for batch in batches:
        _require(type(batch) is list and 1 <= len(batch) <= MAX_BATCH)
        kinds = set()
        for row in batch:
            common = ("type", "creatorAlias", "publicId", "revision", "status")
            _require(type(row) is dict and row.get("status") in ("verified", "unresolved"))
            verified = row["status"] == "verified"
            _shape(row, common + (("stem", "pngSha256", "profileSha256", "pngSize", "profileSize") if verified else ()))
            key = _key(row)
            _require(key in keys and key not in results and row["revision"] == revision)
            kinds.add(key[1])
            if verified:
                _require(_match(row["stem"], STEM) and row["stem"] not in stems
                         and _match(row["pngSha256"], HEX) and _match(row["profileSha256"], HEX)
                         and _int(row["pngSize"], MAX_FILE) and _int(row["profileSize"], MAX_FILE))
                stems.add(row["stem"])
            results[key] = row
        _require(len(kinds) == 1)
    # Empty batches describe discovery only; any attempted proof must account
    # for every candidate explicitly, including unresolved ones.
    _require(not batches or set(results) == set(keys))
    return results


def _assets(rows):
    _require(type(rows) is list and len(rows) <= MAX_PAIRS * 2)
    result, identifiers = {}, set()
    for row in rows:
        _shape(row, ("name", "id", "sha256", "size"))
        name = row["name"]
        _require(_match(name, ASSET) and name not in result and _int(row["id"], 2**63-1)
                 and row["id"] not in identifiers and _match(row["sha256"], HEX)
                 and _int(row["size"], MAX_FILE))
        result[name] = (row["id"], row["sha256"], row["size"])
        identifiers.add(row["id"])
    _require(list(result) == sorted(result))
    return result


def _stems(rows):
    _require(type(rows) is list and len(rows) <= MAX_PAIRS and all(_match(s, STEM) for s in rows))
    _require(rows == sorted(set(rows)))
    return set(rows)


def _inventory(data):
    _shape(data, ("complete", "main", "releaseTag", "releaseId", "assets", "ledger", "browsed", "details", "detailPairs"))
    _require(data["complete"] is True and _match(data["main"], COMMIT)
             and data["releaseTag"] == "community-cursor-library" and _int(data["releaseId"], 2**63-1))
    # Adapter reads every managed release asset and exact page path/link. The
    # GitHub-generated source archives are not managed release asset rows.
    assets = _assets(data["assets"])
    ledger = _assets(data["ledger"])
    browsed, details, exact_details = (_stems(data[k]) for k in ("browsed", "details", "detailPairs"))
    _require(exact_details <= details and all(assets.get(name) == value for name, value in ledger.items()))
    _require(all(all(stem+"."+suffix in ledger for suffix in ("png", "pointify"))
                 for stem in {name.rsplit(".", 1)[0] for name in ledger}))
    return assets, ledger, browsed, details, exact_details


def reconcile(discovery_before, proof_batches, discovery_after, inventory_before, inventory_after):
    """Classify current verified exact pairs; never publish or adopt anything.

    Capture source discovery and complete public inventory on both sides of
    proof batches. Revision is an opaque source-authority fence, not a hash of
    public metadata alone; the future authenticated adapter must guarantee it.
    There is no writer and even a fully verified report is not a write permit.
    """
    keys = _discovery(discovery_before)
    _discovery(discovery_after)
    _require(discovery_before == discovery_after)
    output = _classifications(keys, discovery_before["revision"], proof_batches, inventory_before, inventory_after)
    return {"kind": "read-only-reconciliation", "main": inventory_before["main"],
            "releaseId": inventory_before["releaseId"], "revision": discovery_before["revision"],
            "unidentifiedCount": discovery_before["unresolvedCount"], "rows": output,
            "authorizesWrites": False}


def _classifications(keys, revision, proof_batches, inventory_before, inventory_after):
    results = _proofs(proof_batches, keys, revision)
    assets, ledger, browsed, details, exact_details = _inventory(inventory_before)
    _inventory(inventory_after)
    _require(inventory_before == inventory_after)
    output = []
    for key in keys:
        base = dict(zip(("creatorAlias", "type", "publicId"), key))
        row = results.get(key)
        if row is None or row["status"] != "verified":
            output.append(dict(base, classification="unresolved"))
            continue
        stem = row["stem"]
        names = (stem+".png", stem+".pointify")
        expected = ((row["pngSha256"], row["pngSize"]), (row["profileSha256"], row["profileSize"]))
        present = tuple(assets.get(name) for name in names)
        exact = all(p is not None and p[1:] == e for p, e in zip(present, expected))
        if exact and stem in browsed and stem in exact_details:
            classification = "already-linked-current"
        elif exact and stem not in browsed and (stem not in details or stem in exact_details):
            classification = "exact-unlinked"
        elif present == (None, None) and stem not in browsed and stem not in details:
            classification = "missing-both"
        else:
            classification = "partial-or-mismatched"
        output.append(dict(base, classification=classification, stem=stem,
                           pngSha256=expected[0][0], profileSha256=expected[1][0],
                           assetIds=tuple(p[0] if p is not None else None for p in present),
                           ledgerTracked=all(name in ledger for name in names)))
    return output

REGULAR_KINDS = frozenset(("native-regular", "legacy-regular"))


def creator_regular_keys(discovery, *, alias):
    _shape(discovery, ("schema", "kind", "creatorAlias", "completeWithinRegular", "revision", "rows", "unresolvedCount"))
    _require(type(discovery["schema"]) is int and discovery["schema"] == 1
             and discovery["kind"] == "creator-regular-candidate-scope"
             and _match(alias, ALIAS) and discovery["creatorAlias"] == alias
             and discovery["completeWithinRegular"] is True and _match(discovery["revision"], HEX)
             and type(discovery["rows"]) is list and type(discovery["unresolvedCount"]) is int
             and 0 <= discovery["unresolvedCount"] <= 10 and len(discovery["rows"]) + discovery["unresolvedCount"] <= 10)
    keys = []
    for row in discovery["rows"]:
        _shape(row, ("type", "creatorAlias", "publicId"))
        key = _key(row)
        _require(key[0] == alias and key[1] in REGULAR_KINDS and _match(key[2], ALIAS))
        keys.append(key)
    _require(keys == sorted(set(keys)) and len({k[2] for k in keys}) == len(keys))
    return tuple(keys)


def reconcile_creator_regular(discovery_before, proof_batches, discovery_after, inventory_before, inventory_after, *, alias):
    """Explicitly ONE creator Regular scope; never upgrades this to global coverage."""
    keys = creator_regular_keys(discovery_before, alias=alias)
    creator_regular_keys(discovery_after, alias=alias)
    _require(discovery_before == discovery_after)
    output = _classifications(keys, discovery_before["revision"], proof_batches, inventory_before, inventory_after)
    return {"kind": "read-only-creator-regular-reconciliation", "creatorAlias": alias,
            "coverage": "reviewed-creator-regular-only", "main": inventory_before["main"],
            "releaseId": inventory_before["releaseId"], "revision": discovery_before["revision"],
            "unidentifiedCount": discovery_before["unresolvedCount"], "rows": output, "authorizesWrites": False}
