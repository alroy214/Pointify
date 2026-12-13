"""Single durable known-scope disposable worker. Auth and live use are impossible."""
import re

from account_erasure import Lease, Page, Phase, Rejected, Verification, advance
from erase_neighbor_vector_stars_demo import NeighborVectorStarsDemo, MAX_PAGE
from erase_owned_vector_leaves_demo import OwnedVectorLeafDemo
from erase_profile_handle_demo import erase_fixture_profile, verify_fixture_profile_absent
from erasure_private_backup import PrivateBackupErasure
from erasure_store import _job_key
from expert_private_removal_demo import CLEANUP, remove_sealed_private_pair
from expert_retirement_sequence_demo import ExpertSequenceDemo, _ELIGIBLE
from expert_slot_cleanup_demo import (
    _state_path, observe_recipe_cleanup, retire_recipe_slots_and_private_receipt, stage_recipe_slots,
)
from joined_erasure_verify_demo import observe_joined
from joined_client_leaves_demo import visit as visit_client_leaves
from joined_curated_erasure_demo import visit_curated
from joined_quota_erasure_demo import visit_quota
from joined_historical_expert_erasure_demo import visit_historical


class JoinedKnownScopeErasureDemo:
    def __init__(self, db, store, *, uid, generation, expected_handle, fixture_auth_generations,
                 fixture_writer_exclusive, before_mailbox=None):
        if (type(uid) is not str or not re.fullmatch(r"fixture_[a-f0-9]{32}", uid)
                or type(fixture_auth_generations) is not dict or type(generation) is not int
                or fixture_auth_generations.get(uid) != generation or not callable(fixture_writer_exclusive)
                or before_mailbox is not None and not callable(before_mailbox)):
            raise Rejected("closed synthetic erasure fixture required")
        self.db, self.store, self.uid, self.generation = db, store, uid, generation
        self.key, self.expected_handle = _job_key(uid), expected_handle
        self._fake_auth, self._exclusive = fixture_auth_generations, fixture_writer_exclusive
        self._interrupt = before_mailbox
        self.last_verified = None
        self.last_client_leaves_clear = None
        self.last_curated_clear = None
        self.last_quota_clear = None
        self.last_historical_clear = None
        self.expert = ExpertSequenceDemo(db, store, generation=generation,
                                         fake_writer_exclusive=self._writer, joined_fixture=True)
        proofs = dict(lookup_generation=fixture_auth_generations.get, writes_quiesced=self._fence)
        self.vectors = OwnedVectorLeafDemo(store, **proofs)
        self.stars = NeighborVectorStarsDemo(store, **proofs)
        self.backup = PrivateBackupErasure(store, **proofs)

    def _writer(self, lease):
        return (type(lease) is Lease and lease.owner_uid == self.uid and lease.key == self.key
                and self._fake_auth.get(self.uid) == self.generation and self._exclusive(lease) is True)

    def _fence(self, lease):
        if not self._writer(lease):
            return False
        self.expert._roots(include_private_cleanup=True)
        return self.db.transact(lambda tx: (self.store.assert_current_in_transaction(tx, lease), []),
                                read_only=True) == self.generation

    def fence(self, lease):
        return self._fence(lease)

    def _profile(self, lease, action):
        return action(self.store, lease, expected_handle=self.expected_handle,
                      lookup_generation=self._fake_auth.get, fixture_fenced=self._fence, joined_fixture=True)

    def _read(self, lease, *paths):
        def plan(tx):
            self.expert._bound(tx,lease)
            return self.db.read(tx,*paths), []
        return self.db.transact(plan,read_only=True)

    def _public(self, lease):
        checkpoint, = self._read(lease,_state_path(lease))
        if checkpoint is None:
            raise Rejected("mailbox pending phase not durable")
        if checkpoint.fields.get("state") == "done":
            if retire_recipe_slots_and_private_receipt(self.expert,lease) != "mailbox_cleanup_replayed":
                raise Rejected("mailbox replay unavailable")
            return Page(None,0)
        preflight, retired, sealed = self.expert._status(lease)
        if not retired and self.expert.advance_public(lease) != "synthetic_retirement_committed":
            raise Rejected("public retirement unavailable")
        if not sealed and self.expert.advance_public(lease) != "synthetic_retirement_sealed":
            raise Rejected("public seal unavailable")
        milestone, cleanup = self._read(lease,(_ELIGIBLE,lease.key),(CLEANUP,lease.key))
        if cleanup is None and milestone is None:
            if self.expert.advance_public(lease) != "private_rehearsal_eligibility_recorded":
                raise Rejected("private eligibility unavailable")
        if remove_sealed_private_pair(self.expert,lease) not in (
                "synthetic_private_pair_retired","private_pair_already_retired"):
            raise Rejected("private retirement unavailable")
        if self._interrupt is not None:
            self._interrupt()
        if retire_recipe_slots_and_private_receipt(self.expert,lease) != "mailbox_and_private_receipt_retired":
            raise Rejected("mailbox retirement unavailable")
        # One closed fixture publication and at most ten canonical slots.
        return Page(None, checkpoint.fields["slotCount"])

    def erase_page(self, lease, phase, cursor, limit):
        if phase is not lease.progress.phase or not self._fence(lease):
            raise Rejected("synthetic fence unavailable")
        if phase is Phase.PROFILE_HANDLES and cursor is None:
            removed = visit_historical(self, lease, remove=True)
            removed += visit_quota(self, lease, remove=True)
            removed += visit_curated(self, lease, remove=True)
            removed += visit_client_leaves(self, lease, remove=True)
            result = self._profile(lease,erase_fixture_profile)
            return Page(None, removed + result.examined)
        if phase is Phase.OWN_VECTORS:
            return self.vectors.erase_page(lease,cursor=cursor,limit=limit)
        if phase is Phase.SOCIAL:
            return self.stars.erase_page(lease,cursor=cursor,limit=min(MAX_PAGE,limit))
        if phase is Phase.PRIVATE_BACKUP:
            return self.backup.erase_page(lease,cursor=cursor,limit=limit)
        if phase is Phase.EXPERT_PENDING and cursor is None:
            if self.expert.preserve_pending(lease) not in ("pending_attribution_checkpointed","pending_checkpoint_exists"):
                raise Rejected("pending Expert attribution unavailable")
            if stage_recipe_slots(self.expert,lease) not in ("mailbox_preflight_recorded","mailbox_preflight_replayed"):
                raise Rejected("pending mailbox unavailable")
            return Page(None,0)
        if phase is Phase.EXPERT_PUBLIC and cursor is None:
            return self._public(lease)
        raise Rejected("unknown fixture phase")

    def verify_page(self, lease, cursor, limit):
        if cursor is not None or not self._fence(lease):
            raise Rejected("independent synthetic verification unavailable")
        preflight, retired, sealed = self.expert._status(lease)
        if preflight is None or not retired or not sealed:
            raise Rejected("missing public verification ancestry")
        profile = self._profile(lease,verify_fixture_profile_absent)
        mailbox = observe_recipe_cleanup(self.expert,lease)
        known = observe_joined(self.db,self.store,lease,original_generation=self.generation,preflight=preflight,
                               demo_quiesced=self._fence)
        if not self._fence(lease):
            raise Rejected("synthetic fence changed")
        self.last_verified = (profile,mailbox,known)
        self.last_client_leaves_clear = visit_client_leaves(self, lease, remove=False)
        self.last_curated_clear = visit_curated(self, lease, remove=False)
        self.last_quota_clear = visit_quota(self, lease, remove=False)
        self.last_historical_clear = visit_historical(self, lease, remove=False)
        # Fact of a retained data-bearing public receipt and unresolved legacy,
        # quota and live-writer coverage forbids claiming whole-account absence.
        return Verification(Page(None,0),True)

    def remove_auth(self, lease):
        raise Rejected("whole-account proof unavailable")

    def auth_absent(self, lease):
        raise Rejected("whole-account proof unavailable")

    def step(self, now):
        return advance(self.store,self,self.key,now)
