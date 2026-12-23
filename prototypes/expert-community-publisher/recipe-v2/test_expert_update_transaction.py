"""In-memory versioned Firestore contract fixture, never a live service."""
from copy import deepcopy
from hashlib import sha256
import os
from pathlib import Path
from types import SimpleNamespace
import unittest

from expert_update_transaction import (
    ADMISSION, PREFIX, RECEIPT, STAGE, commit_staged_update, read_update_receipt,
)
from expert_update_render import admit_update, render_admitted_update, read_update_review
from firestore_server import Document, native_erasure_operation_path
from pointify_sprite_renderer import PointifySpriteRenderer
from render_recipe import render_recipe_v2
from publication_limits import utc_day
from publication_gateway import Conflict, Denied, Unavailable
from test_expert_same_record_update import GENERATION, JOB, NOW, OWNER, PUBLICATION, UID, fixture


TRUSTED = ("expertV2TrustedJobs", OWNER + "-" + JOB)
REVIEW = ("expertV2PrivateReviews", OWNER + "-" + JOB)
PUBLIC = ("expertV2PublicMedia", PUBLICATION)
DELIVERY = ("expertGalleryDelivery", PUBLICATION)


class VersionedStore:
    prefix = PREFIX

    def __init__(self, values):
        self.rows = {path: Document("v1", deepcopy(value)) for path, value in values.items()}
        self.batches = []
        self.transactions = []
        self.active = None

    def read(self, tx, *paths, require_complete=False, mask=None):
        assert tx == self.active and require_complete
        self.transactions.append((tx, paths))
        result = []
        for path in paths:
            row = self.rows.get(path)
            if row is not None and mask is not None:
                row = Document(row.version, {key: v for key, v in row.fields.items() if key in mask})
            result.append(deepcopy(row))
        return result

    def write(self, path, values, *, version=None, exists=None):
        assert exists in (None, False)
        return {"path": path, "values": deepcopy(values), "version": version, "exists": exists}

    def transact(self, fn, *, read_only=False):
        self.active = "tx-" + str(len(self.transactions))
        try:
            result, writes = fn(self.active)
            assert not read_only or not writes
            changed = dict(self.rows)
            for write in writes:
                path = write["path"]
                if write["exists"] is False:
                    assert path not in changed and write["version"] is None
                    changed[path] = Document("v1", write["values"])
                    continue
                row = changed[path]
                assert row.version == write["version"]
                if "updateMask" in write:
                    assert set(write["updateMask"]["fieldPaths"]) == set(write["values"])
                    values = row.fields | write["values"]
                else:
                    values = write["values"]
                changed[path] = Document(row.version + "+", values)
            self.rows = changed
            if writes:
                self.batches.append(writes)
            return result
        finally:
            self.active = None


def store_fixture(visibility="hidden"):
    binding, args = fixture(visibility)
    store = VersionedStore({
        ("config", "community"): {"enabled": True, "writesEnabled": True, "publicReadEnabled": True},
        ("config", "expertRecipeQueue"): {"enabled": True, "verifiedUsersEnabled": True,
                                          "individualVisibilityEnabled": True, "sameRecordUpdateEnabled": True},
        ("communityAccountErasureAccountGenerations", UID): {"createdAtMs": GENERATION},
        ("profiles", UID): {"handle": "cosmic_otter_1234", "displayName": "cosmic_otter_1234"},
        TRUSTED: args["trusted"] | {ADMISSION: {"commitment": binding.commitment(UID), "state": "ready",
                                                "lease": "b" * 64, "expiresAt": int(NOW.timestamp()) + 900,
                                                "recipe": args["stage"]["recipe"]}}, REVIEW: args["current_review"] | {STAGE: args["stage"]},
        PUBLIC: args["public"], DELIVERY: {"schema": 1, "publication": PUBLICATION,
                                         "visibility": "hidden" if visibility == "hidden" else "current",
                                         "state": "accepted"},
    })
    return binding, args["stage"]["review"]["sha256"], store


class ExpertTransactionTest(unittest.TestCase):
    def test_exact_masked_commit_and_read_only_reconcile(self):
        for visibility in ("hidden", "visible"):
            binding, reviewed, db = store_fixture(visibility)
            old_public = deepcopy(db.rows[PUBLIC])
            calls = []
            def projection(client, tx, **kwargs):
                self.assertIs(client, db)
                self.assertEqual(tx, db.active)
                self.assertEqual(kwargs["binding"], binding)
                self.assertEqual(kwargs["old_public"], old_public.fields)
                self.assertEqual(kwargs["new_public"]["sha256"], reviewed)
                calls.append("projection")
                return []  # fixture isolates canonical CAS, not projection implementation
            def dispatch(payload):
                calls.append("wake")
                self.assertEqual(set(payload), {"kind", "stableId"})
                return True
            access = SimpleNamespace(client=db)
            result = commit_staged_update(access, UID, binding, reviewed, lambda: NOW,
                                          projection_plan=projection, dispatch=dispatch)
            self.assertEqual(result["id"], PUBLICATION)
            self.assertEqual(result["visibility"], visibility)
            self.assertEqual(calls, ["projection", "wake"])
            self.assertEqual({w["path"] for w in db.batches[0]}, {TRUSTED, REVIEW, PUBLIC, DELIVERY})
            self.assertEqual(db.rows[PUBLIC].fields["emojiCount"], old_public.fields["emojiCount"])
            self.assertEqual(db.rows[PUBLIC].fields["publicationVisibility"], visibility)
            self.assertIsNone(db.rows[REVIEW].fields[STAGE])
            self.assertEqual(db.rows[TRUSTED].fields[RECEIPT]["sha256"], reviewed)
            self.assertEqual(db.rows[DELIVERY].fields["state"], "accepted")
            count = len(db.batches)
            self.assertEqual(read_update_receipt(access, UID, binding, reviewed, lambda: NOW), result)
            self.assertEqual(commit_staged_update(access, UID, binding, reviewed, lambda: NOW,
                                                  projection_plan=projection, dispatch=dispatch), result)
            self.assertEqual(len(db.batches), count)
            self.assertEqual(calls, ["projection", "wake"])

    def test_erasure_generation_gate_and_projection_failure_never_write(self):
        for condition in ("erasure", "generation", "disabled", "projection", "bad_confirmation", "missing_delivery"):
            binding, reviewed, db = store_fixture()
            expected = Unavailable
            def projection(*args, **kwargs):
                raise Unavailable()
            if condition == "erasure":
                db.rows[native_erasure_operation_path(UID)] = Document("v1", {"state": "pending"})
                expected = Denied
            elif condition == "generation":
                db.rows[("communityAccountErasureAccountGenerations", UID)] = Document("v1", {"createdAtMs": GENERATION + 1})
                expected = Conflict
            elif condition == "disabled":
                db.rows[("config", "expertRecipeQueue")].fields["sameRecordUpdateEnabled"] = False
            elif condition == "bad_confirmation":
                reviewed = "c" * 64
                expected = Conflict
            elif condition == "missing_delivery":
                del db.rows[DELIVERY]
            with self.subTest(condition=condition), self.assertRaises(expected):
                commit_staged_update(SimpleNamespace(client=db), UID, binding, reviewed, lambda: NOW,
                                     projection_plan=projection, dispatch=lambda _: False)
            self.assertEqual(db.batches, [])

    def test_absent_expired_or_mismatched_ready_lease_never_writes(self):
        for defect in ("absent", "expired", "claimed", "wrong_commitment", "wrong_recipe"):
            binding, reviewed, db = store_fixture()
            admission = db.rows[TRUSTED].fields[ADMISSION]
            if defect == "absent":
                del db.rows[TRUSTED].fields[ADMISSION]
            elif defect == "expired":
                admission["expiresAt"] = int(NOW.timestamp())
            elif defect == "claimed":
                admission["state"] = "claimed"
            elif defect == "wrong_commitment":
                admission["commitment"] = "a" * 64
            else:
                admission["recipe"] = {}
            with self.subTest(defect=defect), self.assertRaises(Conflict):
                commit_staged_update(SimpleNamespace(client=db), UID, binding, reviewed, lambda: NOW,
                                     projection_plan=lambda *a, **kw: [], dispatch=lambda _: True)
            self.assertEqual(db.batches, [])

    def test_actual_canonical_worker_admission_render_and_review_do_not_publish(self):
        binding, _, db = store_fixture()
        recipe = deepcopy(db.rows[REVIEW].fields[STAGE]["recipe"])
        del db.rows[TRUSTED].fields[ADMISSION]
        db.rows[REVIEW].fields[STAGE] = None
        before = deepcopy(db.rows[PUBLIC])
        access = SimpleNamespace(client=db)
        quota_day = utc_day(NOW)
        account = ("expertV2QuotaAccount", quota_day + "-" + OWNER)
        shared = ("expertV2QuotaCommunity", quota_day)
        lease = admit_update(access, UID, binding, recipe, lambda: NOW)
        self.assertEqual(len(lease), 64)
        self.assertEqual(db.rows[account].fields, {"requests": 1})
        self.assertEqual(db.rows[shared].fields, {"renders": 1, "primary": 0})
        self.assertEqual(admit_update(access, UID, binding, recipe, lambda: NOW), "claimed")
        self.assertEqual(len(db.batches), 1)
        # Reuse the exact verified renderer assets built by the existing CI rehearsal.
        engine = PointifySpriteRenderer(Path(os.environ["POINTIFY_SPRITE_ASSETS"]),
                                        Path(os.environ["POINTIFY_SPRITE_NATIVE"]))
        with self.assertRaises(Conflict):
            render_admitted_update(access, UID, binding, "d" * 64, engine, lambda: NOW)
        self.assertEqual(len(db.batches), 1)
        canonical = render_recipe_v2(engine, recipe)
        result = render_admitted_update(access, UID, binding, lease, engine, lambda: NOW)
        self.assertEqual(result["sha256"], sha256(canonical.payload).hexdigest())
        self.assertEqual(result["status"], "ready_for_review")
        self.assertEqual(db.rows[REVIEW].fields[STAGE]["review"]["payload"], canonical.payload)
        self.assertEqual(admit_update(access, UID, binding, recipe, lambda: NOW), "ready")
        review = read_update_review(access, UID, binding, lambda: NOW)
        self.assertEqual(review["sha256"], result["sha256"])
        self.assertEqual(db.rows[PUBLIC], before)
        self.assertEqual(len(db.batches), 2)
        self.assertEqual({write["path"] for write in db.batches[1]}, {TRUSTED, REVIEW})

    def test_unknown_receipt_is_read_only_failure(self):
        binding, reviewed, db = store_fixture()
        with self.assertRaises(Unavailable):
            read_update_receipt(SimpleNamespace(client=db), UID, binding, reviewed, lambda: NOW)
        self.assertEqual(db.batches, [])
