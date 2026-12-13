"""Bounded vector-only observation, not an erasure Verification or completion gate."""
from dataclasses import dataclass

from account_erasure import Lease, Phase, Rejected
from erase_neighbor_vector_stars_demo import MAX_PAGE as STAR_PAGE, _inventory
from erase_owned_vector_leaves_demo import OwnedVectorLeafDemo
from firestore_server import FirestoreError
from vector_erasure_inventory import (
    InventoryUnavailable, PAGE_MAX as REACTION_PAGE, inventory_authored_reactions, inventory_roots,
)
from vector_star_orphan_census import CensusIncomplete, MAX_PAGE as ORPHAN_PAGE, _child_present, census_page

MAX_PAGES = 8


@dataclass(frozen=True, slots=True)
class VectorObservation:
    findings: tuple[str, ...]
    complete_for_scope: bool
    # A zero result never certifies removal of other private data, Auth,
    # unknown legacy schemas, or that live writers are fenced.


def _read_pages(read, finding, reasons, name):
    cursor, seen = None, set()
    for _ in range(MAX_PAGES):
        page, cursor = read(cursor)
        reasons.update(finding(page))
        if cursor is None:
            return True
        if cursor in seen:
            break
        seen.add(cursor)
    reasons.add(name + "_coverage_incomplete")
    return False


class VectorVerifyPreflightDemo:
    def __init__(self, store, *, lookup_generation, writes_quiesced):
        self._leaves = OwnedVectorLeafDemo(
            store, lookup_generation=lookup_generation, writes_quiesced=writes_quiesced,
        )
        self._store, self._db = store, store._db
        self._lookup_generation, self._writes_quiesced = lookup_generation, writes_quiesced

    def observe(self, lease):
        self._leaves._loopback_only()
        if type(lease) is not Lease or lease.progress.phase is not Phase.VERIFY:
            raise Rejected("valid demo VERIFY lease required")
        uid, db, store = lease.owner_uid, self._db, self._store

        def pin(expected=None):
            generation = db.transact(
                lambda tx: (store.assert_current_in_transaction(tx, lease), []), read_only=True,
            )
            observed = self._lookup_generation(uid)
            if (type(observed) is not int or observed != generation
                    or expected is not None and generation != expected
                    or self._writes_quiesced(lease) is not True):
                raise Rejected("demo generation and writer quiescence required")
            return generation

        generation = pin()
        reasons = set()
        coverage = True
        try:
            roots = inventory_roots(db, uid=uid)
            reasons.update(roots.incomplete)
            if roots.profile:
                reasons.add("profile_present")
            if roots.handles:
                reasons.add("handle_present")
            if roots.designs:
                reasons.add("vectors_present")
            if _child_present(db, ("profiles", uid)):
                reasons.add("profile_descendants")
            try:
                if self._leaves.verify_absence(lease).associated_data_found:
                    reasons.add("vectors_present")
            except Rejected:
                reasons.add("owned_vector_verification_incomplete")

            def reaction_read(cursor):
                page = inventory_authored_reactions(db, uid=uid, after=cursor, limit=REACTION_PAGE)
                return page, page.next_cursor

            def star_read(cursor):
                rows = db.transact(
                    lambda tx: (_inventory(db, tx, cursor, STAR_PAGE), []), read_only=True,
                )
                return rows[:STAR_PAGE], rows[STAR_PAGE-1] if len(rows) > STAR_PAGE else None

            def orphan_read(cursor):
                page = census_page(db, uid=uid, after=cursor, limit=ORPHAN_PAGE, include_reaction_descendants=True)
                return page, page.next_cursor

            coverage &= _read_pages(reaction_read, lambda p: set(p.incomplete)
                                    | ({"authored_reactions_present"} if p.authored else set()),
                                    reasons, "reaction")
            coverage &= _read_pages(star_read, lambda rows: {"authored_stars_present"}
                                    if any(p[3] == uid for p in rows) else set(), reasons, "star")
            coverage &= _read_pages(orphan_read, lambda p: {f.state for f in p.findings}, reasons, "orphan")
        except (Rejected, InventoryUnavailable, CensusIncomplete, FirestoreError, KeyError, TypeError, ValueError):
            reasons.add("vector_inventory_incomplete")
            coverage = False
        pin(generation)  # Reject expiry or generation/fence change across non-transactional census.
        return VectorObservation(tuple(sorted(reasons)), coverage and not reasons)
