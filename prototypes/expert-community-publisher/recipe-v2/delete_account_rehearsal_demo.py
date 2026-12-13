"""Closed-world disposable fixture wiring only. Do not register or deploy."""
import os
import re

from account_erasure import Page, Phase, Rejected, Verification, advance
from delete_account_function import Readiness, _handler
from erase_profile_handle_demo import erase_fixture_profile, verify_fixture_profile_absent
from erase_neighbor_vector_stars_demo import NeighborVectorStarsDemo, MAX_PAGE
from erase_owned_vector_leaves_demo import OwnedVectorLeafDemo
from erasure_private_backup import PrivateBackupErasure
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _EXPERT, _VECTOR, _job_key
from firestore_server import Firestore
from vector_erasure_inventory import inventory_roots
from vector_star_orphan_census import _child_present
from vector_verify_preflight_demo import VectorVerifyPreflightDemo

_ALLOWED_COLLECTIONS = {_JOB, _EXPERT, _VECTOR, "designs", "pointifyPrivateBackups"}
_FAKE_UID = re.compile(r"closed_erasure_[a-f0-9]{32}")


class DeleteAccountRehearsal:
    """One fake subject, exclusive throwaway store, no real Auth class."""
    def __init__(self, db, store, verified, token, fake_auth_generations, *, before_backup=lambda: None, expected_handle=None):
        host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
        self.uid = verified.identity.uid
        if (not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", host)
                or type(db) is not Firestore
                or db.url != f"http://{host}/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents"
                or type(store) is not FirestoreErasureStore or store._db is not db or store._demo is not True
                or type(self.uid) is not str or not _FAKE_UID.fullmatch(self.uid)
                or type(fake_auth_generations) is not dict):
            raise Rejected("isolated fixture required")
        self.db, self.store = db, store
        self.key, self.generation = _job_key(self.uid), verified.created_at_ms
        self.fake_auth, self.effects = fake_auth_generations, []
        self.before_backup, self.expected_handle = before_backup, expected_handle
        guards = dict(lookup_generation=self.fake_auth.get, writes_quiesced=self._fixture_fenced)
        self.vectors = OwnedVectorLeafDemo(store, **guards)
        self.stars = NeighborVectorStarsDemo(store, **guards)
        self.backup = PrivateBackupErasure(store, **guards)
        self.vector_verify = VectorVerifyPreflightDemo(store, **guards)

        def authenticate(presented):
            if presented != token or self.fake_auth.get(self.uid) != self.generation:
                raise Rejected("fixture owner proof required")
            return verified

        # Enabled solely inside this closed-world test harness. Never use
        # hard-coded readiness in the actual default-disabled function.
        self.request = _handler(authenticate, store, lambda _: Readiness(True, True, True, True))

    def _audit_fixture_roots(self):
        reply = self.db.request("POST", ":listCollectionIds", {"pageSize": 20})
        ids = reply.get("collectionIds", [])
        if (reply.get("nextPageToken") or type(ids) is not list
                or any(type(name) is not str or name not in _ALLOWED_COLLECTIONS
                       | ({"profiles", "handles"} if self.expected_handle is not None else set()) for name in ids)):
            raise Rejected("unknown fixture collection: no cleanup or Auth completion")

    def _lease(self, lease):
        pinned = self.db.transact(lambda tx: (self.store.assert_current_in_transaction(tx, lease), []),
                                  read_only=True)
        if lease.owner_uid != self.uid or pinned != self.generation:
            raise Rejected("fixture lease mismatch")

    def _fixture_fenced(self, lease):
        self._lease(lease)
        self._audit_fixture_roots()
        return self.fake_auth.get(self.uid) == self.generation

    def step(self, now):
        return advance(self.store, self, self.key, now)

    def fence(self, lease):
        return self._fixture_fenced(lease)

    def erase_page(self, lease, phase, cursor, limit):
        if not self._fixture_fenced(lease):
            raise Rejected("synthetic generation changed")
        if phase is Phase.PROFILE_HANDLES:
            if self.expected_handle is not None:
                return erase_fixture_profile(
                    self.store, lease, expected_handle=self.expected_handle,
                    lookup_generation=self.fake_auth.get, fixture_fenced=self._fixture_fenced,
                )
            roots = inventory_roots(self.db, uid=self.uid)
            if cursor is not None or roots.profile or roots.handles or roots.incomplete or _child_present(
                    self.db, ("profiles", self.uid)):
                raise Rejected("unsupported profile/handle fixture")
            return Page(None, 0)
        if phase is Phase.OWN_VECTORS:
            return self.vectors.erase_page(lease, cursor=cursor, limit=limit)
        if phase is Phase.SOCIAL:
            return self.stars.erase_page(lease, cursor=cursor, limit=min(limit, MAX_PAGE))
        if phase is Phase.PRIVATE_BACKUP:
            self.before_backup()
            return self.backup.erase_page(lease, cursor=cursor, limit=limit)
        if phase in (Phase.EXPERT_PENDING, Phase.EXPERT_PUBLIC) and cursor is None:
            # No Expert data is supported by this particular fixture. Root
            # census above rejects any Expert, quota, legacy or unknown root.
            return Page(None, 0)
        raise Rejected("unsupported fixture phase")

    def verify_page(self, lease, cursor, limit):
        if cursor is not None or not self._fixture_fenced(lease):
            raise Rejected("verification unavailable")
        vector = self.vector_verify.observe(lease)
        backup = self.backup.verify_absence(lease)
        self._audit_fixture_roots()
        self._lease(lease)
        profile_clear = self.expected_handle is None or verify_fixture_profile_absent(
            self.store, lease, expected_handle=self.expected_handle,
            lookup_generation=self.fake_auth.get, fixture_fenced=self._fixture_fenced,
        )
        verified_absence = profile_clear and vector.complete_for_scope and backup.associated_data_found is False
        self.effects.append("independent_fixture_verify")
        return Verification(Page(None, 0), not verified_absence)

    def remove_auth(self, lease):
        # Durable #154/#159 transition to AUTH already required independent VERIFY.
        # This exclusive fake fixture has no other worker that can advance it.
        self._lease(lease)
        self._audit_fixture_roots()
        if lease.progress.phase is not Phase.AUTH:
            raise Rejected("independent owner verification required")
        if self.fake_auth.get(self.uid) != self.generation:
            raise Rejected("original synthetic Auth generation changed")
        del self.fake_auth[self.uid]
        self.effects.append("fake_auth_removed")

    def auth_absent(self, lease):
        self._lease(lease)
        self._audit_fixture_roots()
        if lease.progress.phase is not Phase.AUTH:
            raise Rejected("independent verification did not finish")
        return self.uid not in self.fake_auth
