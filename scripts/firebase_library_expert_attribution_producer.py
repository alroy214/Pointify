"""Unmounted owner-only Expert attribution v2 producer.

Called only inside the complete, already-authorized read-only catalog transaction.
No request fields, route, credential, writer, or live activation are defined here.
"""
from dataclasses import replace
from hashlib import sha256
from hmac import digest as hmac_digest
import json

from creator_portfolio_enrollment import (
    ALIAS, CreatorEnrollmentUnavailable, _owner, _scope, _private_owner_path, _alias_path,
)
from creator_portfolio_guest import _regular, _experts, _safe_row, EXPERT_FIELDS
from firebase_gallery_attribution import resolve_expert_owner
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from creator_portfolio_enrollment import HANDLE
from firebase_library_source_snapshot import PrivateCatalogRow
from firebase_library_exact_top import ExactPublicGalleryItem
from firebase_library_expert_attribution_scope import (
    _DerivedCreatorRead, _batch, _expert_query, _owner_docs, _probe_docs,
    _valid_context, allows_expert_attribution_extension,
)
from firebase_library_source_snapshot import PREFIX
from firebase_library_transport_scope import allows_catalog_operation
from firebase_library_visibility_review import _owner_allowed
from firestore_server import Firestore, decode_fields


def _need(ok):
    if not ok:
        raise Unavailable()


def _canonical(value):
    return json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":")).encode("ascii")


class _PortfolioRead:
    """One private continuation. Only observed source owner and read results advance it."""
    def __init__(self, db, scope, check):
        _need(_valid_context(scope) and db.prefix == PREFIX)
        self.db, self.scope, self.check = db, scope, check
        self.prefix = db.prefix
        self._expert_done = False
        self.expert_versions = {}
        self._batch_stage = set()

    def path(self, segments):
        return self.db.path(segments)

    def request(self, method, suffix, body):
        self.check()
        _need(method == "POST" and suffix in (":batchGet", ":runQuery")
              and type(body) is dict and body.get("transaction") == self.scope.transaction)
        expert_query = suffix == ":runQuery" and body == _expert_query(self.scope)
        if expert_query:
            _need(not self._expert_done and self.scope.expert_page < 8)
        extra = allows_expert_attribution_extension(method, suffix, body, scope=self.scope, enabled=True)
        if extra:
            # The live transport has a second, default-off scoped fence. Never
            # fall back to generic credentials or direct HTTP if it denies.
            result = self.db._read_catalog_creator_extension(method, suffix, body, self.scope)
        else:
            _need(allows_catalog_operation(method, suffix, body))
            result = self.db.request(method, suffix, body)
        self.check()
        if expert_query:
            self._advance_expert(result)
        return result

    def _advance_expert(self, rows):
        _need(type(rows) is list and 1 <= len(rows) <= 17)
        previous = self.scope.previous_expert
        owner = sha256(self.scope.uid.encode("ascii")).hexdigest()
        count = 0
        for i, row in enumerate(rows):
            _need(type(row) is dict and type(row.get("readTime")) is str)
            timestamp(row["readTime"])
            if "document" not in row:
                _need(i == len(rows) - 1)
                continue
            doc = row["document"]
            _need(type(doc) is dict and type(doc.get("name")) is str)
            ident = doc["name"].rsplit("/", 1)[-1]
            next_scope = replace(self.scope, expert_page=1, previous_expert=ident)
            _need(_valid_context(next_scope) and doc["name"] == self.path(("expertV2PublicMedia", ident))
                  and (previous is None or ident > previous))
            created, version = timestamp(doc["createTime"]), timestamp(doc["updateTime"])
            _need(ident not in self.expert_versions and version >= created)
            self.expert_versions[ident] = (created, version)
            data = decode_fields(doc["fields"])
            _need(data.get("ownerKey") == owner and data.keys() <= set(EXPERT_FIELDS))
            previous, count = ident, count + 1
        _need(count <= 16)
        if count < 16:
            self._expert_done = True
        else:
            _need(self.scope.expert_page < 7)
            self.scope = replace(self.scope, expert_page=self.scope.expert_page + 1, previous_expert=previous)

    def read(self, tx, *documents, mask=None, require_complete=False):
        _need(tx == self.scope.transaction and require_complete is True and bool(documents))
        uid = self.scope.uid
        slots = tuple(("designs", uid + "_" + str(slot)) for slot in range(1, 11))
        probes = tuple(_probe_docs(uid, self.scope.eligible_regular))
        if mask == ["schema"] and documents == probes:
            # The original #819 helper reads the paired masks together. Preserve
            # its result order while retaining the catalog's sixteen-doc cap.
            result = []
            for offset in range(0, len(documents), 16):
                result.extend(Firestore.read(self, tx, *documents[offset:offset + 16],
                                             mask=mask, require_complete=True))
            return result
        _need(len(documents) <= 16)
        values = Firestore.read(self, tx, *documents, mask=mask, require_complete=True)
        if documents == (_private_owner_path(uid, self.scope.generation),):
            _need("forward" not in self._batch_stage and values[0] is not None
                  and values[0].fields.keys() == {"alias", "cursorKey"})
            alias = values[0].fields["alias"]
            _need(type(alias) is str and ALIAS.fullmatch(alias) is not None)
            self.scope = replace(self.scope, alias=alias)
            self._batch_stage.add("forward")
        if documents == slots:
            _need("slots" not in self._batch_stage)
            # _regular_rows checks all owner/slot/date/generation semantics
            # before requesting the exact binding probes for these rows.
            eligible = tuple(slot for slot, row in enumerate(values, 1)
                             if row is not None and row.fields.get("status") == "published")
            self.scope = replace(self.scope, eligible_regular=eligible)
            self._batch_stage.add("slots")
        return values


def _portfolio(db, tx, publication, uid, generation, check):
    scoped = _PortfolioRead(db, _DerivedCreatorRead(tx, publication, uid, generation), check)
    try:
        # Reuse the EXACT #819 enrollment and full portfolio proof; no creation.
        observed, name = _owner(scoped, tx, uid)
        _need(observed == generation)
        (owner,) = scoped.read(tx, _private_owner_path(uid, generation), require_complete=True)
        alias = scoped.scope.alias
        (reverse,) = scoped.read(tx, _alias_path(alias), require_complete=True)
        _need(reverse is not None and type(reverse.fields.get("generation")) is int)
        owner_scope = _scope(alias, owner, reverse, uid, generation, name)
        seen, experts = set(), {}
        for kind, loader in (("regular", _regular), ("expert", _experts)):
            for proof in loader(scoped, tx, owner_scope, check):
                check()
                row, _ = _safe_row(owner_scope, kind, proof)
                _need(row["id"] not in seen)
                seen.add(row["id"])
                if kind == "expert":
                    _need(proof[0] not in experts)
                    experts[proof[0]] = (proof[2], row["imageSha256"])
        _need(scoped._expert_done)
        return owner_scope, experts, scoped.expert_versions
    except CreatorEnrollmentUnavailable:
        raise Unavailable() from None


def collect_expert_attribution(db, tx, source_items, check, *, enabled=False):
    """Private complete proof, using only the authoritative source/item pairs.

    The complete catalog may prove undated legacy visibility without a trusted
    job; attribution v2 intentionally rejects that fallback. All eligible rows
    must have current exact ownership and preexisting enrollment, or no v2.
    """
    _need(enabled is True and getattr(db, "catalog_attribution_v2", False) is True
          and db.prefix == PREFIX and type(source_items) is tuple and len(source_items) <= 200)
    by_owner, seen = {}, set()
    for source, item in source_items:
        check()
        _need(type(source) is PrivateCatalogRow and type(item) is ExactPublicGalleryItem)
        publication = source.name.rsplit("/", 1)[-1]
        owner_key = source.fields.get("ownerKey")
        _need(source.name == db.path(("expertV2PublicMedia", publication)) and publication not in seen
              and source.fields.get("status") == "published"
              and source.fields.get("publicationVisibility", "visible") == "visible"
              and item.kind == "expert")
        seen.add(publication)
        uid = resolve_expert_owner(db, tx, publication, owner_key, require_complete=True)
        _need(type(uid) is str and sha256(uid.encode("ascii")).hexdigest() == owner_key)
        generation, allowed = _owner_allowed(db, tx, uid, owner_key)
        _need(allowed is True and _valid_context(_DerivedCreatorRead(tx, publication, uid, generation)))
        key = (uid, generation)
        by_owner.setdefault(key, []).append((publication, source, item))
    result = []
    for (uid, generation), rows in by_owner.items():
        check()
        owner, portfolio, versions = _portfolio(db, tx, rows[0][0], uid, generation, check)
        _need(set(portfolio) == {publication for publication, _, _ in rows})
        for publication, source, item in rows:
            date, png = portfolio[publication]
            normalized = None if date is None else "%s.%sZ" % timestamp(date)
            _need(normalized == item.published_at and png == item.png_sha256
                  and versions.get(publication) == (timestamp(source.created_at), timestamp(source.version)))
            public = {"publicationId": publication, "stem": item.stem, "sha256": png,
                      "profileSha256": item.profile_sha256, "publishedAt": item.published_at,
                      "alias": owner.alias, "name": owner.public_name, "generation": generation}
            # Stable across independent exact captures, changes when current
            # source/owner/public metadata changes. No raw UID, tx or secret.
            fence = _canonical({"public": public, "sourceVersion": source.version,
                                "sourceCreatedAt": source.created_at})
            public["sourceFence"] = hmac_digest(owner.cursor_key, b"pointify-expert-source-fence-v2\n" + fence,
                                                "sha256").hex()
            result.append(public)
    check()
    return sorted(result, key=lambda row: row["stem"])


def proof_commitment(expert, proof):
    """Same byte contract as reviewed client 98930db; no source authority here."""
    _need(type(expert) is dict and type(proof) is list
          and len(expert["rows"]) == len(proof) <= 200)
    entries = {row["row"]["stem"]: row for row in expert["rows"]}
    _need(len(entries) == len(proof) and {row["stem"] for row in proof} == set(entries))
    publications = set()
    for row in proof:
        _need(type(row) is dict and row.keys() == {"publicationId", "stem", "sha256", "profileSha256",
              "publishedAt", "alias", "name", "generation", "sourceFence"}
              and row["publicationId"] not in publications
              and _valid_context(_DerivedCreatorRead("T", row["publicationId"], "owner", row["generation"], row["alias"]))
              and type(row["name"]) is str and row["name"].startswith("@")
              and HANDLE.fullmatch(row["name"][1:]) is not None
              and all(type(row[k]) is str and len(row[k]) == 64 and all(c in "0123456789abcdef" for c in row[k])
                      for k in ("sha256", "profileSha256", "sourceFence")))
        publications.add(row["publicationId"])
        entry = entries[row["stem"]]
        moment = row["publishedAt"]
        opaque = (sha256(("pointify-undated-expert-v1\n" + row["publicationId"]).encode("ascii")).hexdigest()
                  if moment is None else token("expert", row["publicationId"], moment))
        stem = "cursor-" + sha256((opaque + row["sha256"] + row["profileSha256"]).encode("ascii")).hexdigest()
        _need(row["stem"] == stem and row["sha256"] == entry["pngDigest"]
              and row["profileSha256"] == entry["profileDigest"]
              and moment == entry["row"]["publishedAt"])
    canonical = _canonical({"schema": 2, "revision": expert["revision"],
                            "expert": sorted(proof, key=lambda row: row["stem"])})
    return sha256(b"pointify-expert-library-proof-v2\n" + canonical).hexdigest()
