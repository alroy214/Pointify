"""Synthetic report submission tests; no live endpoint, token, data or send."""
from dataclasses import dataclass
from datetime import datetime, timezone, timedelta
import copy
import unittest

from firestore_server import Document, Timestamp, native_erasure_operation_path
from report_notification_contract import PrivateModerationScope
from report_notification_delivery import PREFIX, PROJECT, NOTICE_COLLECTION, RATE_COLLECTION, _opaque
from report_submission import (
    LIMIT_ACTOR, LIMIT_GLOBAL, LIMIT_TARGET, OnePrivateTest, PREPARED, SENDING, DELIVERED, UNKNOWN,
    _paths, submit_report,
)

NOW = datetime(2026, 12, 28, 12, tzinfo=timezone.utc)
SERVER_TIME = Timestamp("2026-12-28T12:00:00Z")
UID, OWNER, DESIGN = "fixture_reporter", "fixture_design_owner", "fixture_design"
KEY = b"fictional-testing-secret-012345678901"
SCOPE = PrivateModerationScope(123, 456, "fictional-master", "fictional-moderation")
TOKEN = "ghs_fixture_fixture_fixture"


class MemoryFirestore:
    prefix = PREFIX

    def __init__(self):
        self.rows = {}
        self.commits = []
        self.lose_ack_state = None
        self.fail_transition = None
        self.put(("config", "community"), {"enabled": True, "writesEnabled": True})

    def put(self, path, values):
        self.rows[path] = Document(f"seed-{len(self.rows)}", values)

    def read(self, tx, *paths, require_complete=False):
        assert tx and require_complete
        return [self.rows.get(path) for path in paths]

    def write(self, path, values, *, exists=None, version=None):
        return {"update": {"name": PREFIX + "/" + "/".join(path), "fields": values},
                "currentDocument": {"exists": exists} if version is None else {"updateTime": version}}

    def transact(self, callback):
        outcome, writes = callback(object())
        next_rows = copy.deepcopy(self.rows)
        updated_state = None
        for w in writes:
            path = tuple(w["update"]["name"][len(PREFIX)+1:].split("/"))
            previous = next_rows.get(path)
            guard = w["currentDocument"]
            assert (guard == {"exists": False} and previous is None) or (
                previous is not None and guard == {"updateTime": previous.version})
            values = copy.deepcopy(w["update"]["fields"])
            if "updateTransforms" in w:
                assert w["updateTransforms"] == [{"fieldPath": "createdAt", "setToServerValue": "REQUEST_TIME"}]
                assert "createdAt" not in values
                values["createdAt"] = SERVER_TIME
            if path[0] == NOTICE_COLLECTION and "state" in values:
                updated_state = values["state"]
            next_rows[path] = Document(f"tx-{len(self.commits)}", values)
        if self.fail_transition is not None and updated_state == self.fail_transition:
            raise OSError("fixture transition failed")
        self.rows = next_rows
        if writes:
            self.commits.append(copy.deepcopy(writes))
        if self.lose_ack_state is not None and updated_state == self.lose_ack_state:
            self.lose_ack_state = None
            raise OSError("fixture ambiguous commit acknowledgement")
        return outcome


class SubmissionTests(unittest.TestCase):
    def setUp(self):
        self.db = MemoryFirestore()
        self.db.put(("designs", DESIGN), {"ownerUid": OWNER, "status": "published"})
        self.uid = UID
        self.claims = {"iss": "https://securetoken.google.com/" + PROJECT, "aud": PROJECT,
                       "email_verified": True, "sub": UID}
        self.posts, self.tokens, self.lookups, self.readbacks = [], [], [], []
        self.private = True
        self.issue_ack_lost = False
        self.erase_on_token = False
        self.delete_on_token = False
        self.complete_lookup = True
        self.lookup_multiplicity = 1
        self.force_no_lookup_result = False
        self.readback_mode = 'exact'
        self.clock = NOW

    def token(self, installation, request):
        self.tokens.append(request)
        if self.erase_on_token:
            p = native_erasure_operation_path(OWNER)
            self.db.put((p[0], p[1].upper()), {"test": True})
        if self.delete_on_token:
            del self.db.rows[_paths(KEY, self.uid, DESIGN)[0]]
        return {"token": TOKEN, "permissions": {"issues": "write"},
                "repositories": [{"id": SCOPE.repository_id, "full_name": SCOPE.full_name,
                                  "private": self.private}]}

    def post(self, url, token, payload):
        self.assertEqual(url, SCOPE.issues_url)
        self.assertEqual(token, TOKEN)
        report, ledger, reference = _paths(KEY, self.uid, DESIGN)
        self.assertEqual(self.db.rows[ledger].fields["state"], SENDING)
        self.assertEqual(self.db.rows[report].fields["createdAt"], SERVER_TIME)
        self.assertEqual(self.db.rows[ledger].fields["createdAt"], SERVER_TIME)
        for private in (self.uid, DESIGN, OWNER, "abuse"):
            self.assertNotIn(private, str(payload))
        self.posts.append({**payload, "number": 1, "repository_url": SCOPE.repository_url,
                           "html_url": f"https://github.com/{SCOPE.full_name}/issues/1",
                           "assignees": [{"login": SCOPE.owner}]})
        if self.issue_ack_lost:
            raise OSError("fixture issue created, response lost")
        return self.posts[-1]

    def read_issue(self, url, token):
        self.readbacks.append(url)
        self.assertEqual(url, SCOPE.issues_url + "/1")
        self.assertEqual(token, TOKEN)
        if self.readback_mode == "lost":
            raise OSError("fixture GET response lost")
        if self.readback_mode == "missing":
            return None
        if self.readback_mode == "wrong":
            return {**self.posts[-1], "number": 2, "html_url": f"https://github.com/{SCOPE.full_name}/issues/2"}
        if self.readback_mode == "wrong_owner":
            return {**self.posts[-1], "assignees": [{"login": "fixture-not-owner"}]}
        return self.posts[-1]

    def lookup(self, url, token, reference):
        self.lookups.append(reference)
        self.assertEqual(url, SCOPE.issues_url)
        self.assertEqual(token, TOKEN)
        matches = [] if self.force_no_lookup_result else self.posts * self.lookup_multiplicity
        return {"complete": self.complete_lookup, "matches": matches}

    def submit(self, action="submit", reason="abuse", **kwargs):
        return submit_report("Bearer fixture", DESIGN, reason, action, db=self.db, key=KEY, scope=SCOPE,
            verify_claims=lambda token: self.claims, acquire_token=self.token, post_issue=self.post,
            read_issue=self.read_issue, reconcile_issue=self.lookup, clock=lambda: self.clock, raw_body_size=kwargs.pop("raw_body_size", 64), **kwargs)

    def ledger(self):
        return self.db.rows.get(_paths(KEY, self.uid, DESIGN)[1])

    def test_canonical_report_and_notice_created_atomically_server_time_then_once(self):
        self.assertEqual(self.submit(), "completed")
        self.assertEqual(self.submit(), "completed")
        self.assertEqual(len(self.posts), 1)
        self.assertEqual(len(self.tokens), 1)
        self.assertEqual(self.readbacks, [SCOPE.issues_url + "/1"])
        report, ledger, _ = _paths(KEY, UID, DESIGN)
        self.assertEqual(self.db.rows[report].fields, {"actorUid": UID, "reason": "abuse", "details": "",
            "createdAt": SERVER_TIME})
        self.assertEqual(self.db.rows[ledger].fields["state"], DELIVERED)
        self.assertEqual(len(self.db.commits[1]), 3)
        self.assertEqual(sum("updateTransforms" in w for w in self.db.commits[1]), 2)
        for value in (UID, OWNER, DESIGN, "abuse"):
            self.assertNotIn(value, str(self.db.rows[ledger].fields))

    def test_valid_post_without_exact_positive_get_never_completes_or_reposts(self):
        for mode in ("missing", "wrong", "lost", "wrong_owner"):
            with self.subTest(mode=mode):
                self.setUp()
                self.readback_mode = mode
                self.assertEqual(self.submit(), "waiting")
                self.assertEqual(self.ledger().fields["state"], UNKNOWN)
                self.assertEqual(len(self.posts), 1)
                self.assertEqual(self.readbacks, [SCOPE.issues_url + "/1"])
                self.assertEqual(self.submit(), "waiting")
                self.assertEqual(self.submit("recover"), "completed")
                self.assertEqual(len(self.posts), 1)

    def test_legacy_direct_report_never_retrofit(self):
        report, _, _ = _paths(KEY, UID, DESIGN)
        self.db.put(report, {"actorUid": UID, "reason": "abuse", "details": "", "createdAt": SERVER_TIME})
        self.assertEqual(self.submit(), "existing_untracked")
        self.assertEqual(self.submit("recover"), "existing_untracked")
        self.assertFalse(self.posts or self.tokens or self.ledger())

    def test_config_bad_scope_prepared_retry_explicit(self):
        self.private = False
        self.assertEqual(self.submit(), "saved_pending")
        self.assertEqual(self.ledger().fields["state"], PREPARED)
        self.assertEqual(self.submit(), "saved_pending")
        self.assertEqual(len(self.tokens), 1)
        self.private = True
        self.assertEqual(self.submit("recover"), "completed")
        self.assertEqual(len(self.posts), 1)

    def test_creation_ack_lost_can_recover_from_prepared(self):
        self.db.lose_ack_state = PREPARED
        self.assertEqual(self.submit(), "waiting")
        self.assertEqual(self.ledger().fields["state"], PREPARED)
        self.assertEqual(self.tokens, [])
        self.assertEqual(self.submit("recover"), "completed")
        self.assertEqual(len(self.posts), 1)

    def test_sending_ack_lost_and_no_issue_never_resend(self):
        self.db.lose_ack_state = SENDING
        self.assertEqual(self.submit(), "waiting")
        self.assertEqual(self.ledger().fields["state"], SENDING)
        self.assertEqual(self.submit("recover"), "waiting")
        self.assertFalse(self.posts)
        self.assertEqual(len(self.lookups), 1)

    def test_issue_ack_lost_needs_unique_complete_positive_readback(self):
        self.issue_ack_lost = True
        self.assertEqual(self.submit(), "waiting")
        self.assertEqual(self.ledger().fields["state"], UNKNOWN)
        self.complete_lookup = False
        self.assertEqual(self.submit("recover"), "waiting")
        self.complete_lookup = True
        self.lookup_multiplicity = 2
        self.assertEqual(self.submit("recover"), "waiting")
        self.lookup_multiplicity = 1
        self.assertEqual(self.submit("recover"), "completed")
        self.assertEqual(len(self.posts), 1)

    def test_finish_failed_then_readback(self):
        self.db.fail_transition = DELIVERED
        self.assertEqual(self.submit(), "waiting")
        self.assertEqual(self.ledger().fields["state"], SENDING)
        self.db.fail_transition = None
        self.assertEqual(self.submit("recover"), "completed")
        self.assertEqual(len(self.posts), 1)

    def test_erasure_owner_uppercase_during_token_prevents_send(self):
        self.erase_on_token = True
        self.assertEqual(self.submit(), "waiting")
        self.assertEqual(self.ledger().fields["state"], PREPARED)
        self.assertFalse(self.posts)

    def test_report_deleted_during_token_prevents_send(self):
        self.delete_on_token = True
        self.assertEqual(self.submit(), "waiting")
        self.assertFalse(self.posts)

    def test_no_native_report_on_disabled_actor_hold_own_target_or_unverified(self):
        checks = [
            (("config", "community"), {"enabled": False, "writesEnabled": True}),
            (("config", "community"), {"enabled": True, "writesEnabled": False}),
            (("members", UID), {"accountDeletionHold": True}),
            (("members", UID), {"accountDeletionHold": Timestamp("2026-12-28T13:00:00Z")}),
            (("designs", DESIGN), {"ownerUid": UID, "status": "published"}),
            (("designs", DESIGN), {"ownerUid": OWNER, "status": "draft"}),
        ]
        for path, values in checks:
            with self.subTest(path=path, keys=list(values)):
                self.setUp()
                self.db.put(path, values)
                self.assertEqual(self.submit(), "rejected")
                self.assertFalse(self.posts or self.tokens or self.ledger())
        self.setUp()
        self.claims["email_verified"] = False
        self.assertEqual(self.submit(), "rejected")
        self.assertFalse(self.db.commits or self.tokens)

    def test_actor_uppercase_and_canonical_fences_and_expired_hold(self):
        for uid in (UID, OWNER):
            for upper in (False, True):
                self.setUp()
                base = native_erasure_operation_path(uid)
                self.db.put((base[0], base[1].upper() if upper else base[1]), {"fixture": True})
                self.assertEqual(self.submit(), "rejected")
                self.assertFalse(self.ledger() or self.tokens)
        self.setUp()
        self.db.put(("members", UID), {"accountDeletionHold": Timestamp("2026-12-28T11:00:00Z")})
        self.assertEqual(self.submit(), "completed")

    def test_invalid_ingress_and_actor_global_limits_before_token(self):
        self.assertEqual(self.submit(raw_body_size=513), "rate_limited")
        self.assertEqual(self.submit(reason="invalid"), "rejected")
        self.assertFalse(self.tokens or self.db.commits)
        self.private = False
        self.assertEqual(self.submit(), "saved_pending")
        for _ in range(LIMIT_ACTOR - 1):
            self.assertEqual(self.submit("recover"), "saved_pending")
        self.assertEqual(self.submit("recover"), "rate_limited")
        self.assertEqual(len(self.tokens), LIMIT_ACTOR)
        self.setUp()
        for n in range(LIMIT_GLOBAL):
            self.claims["sub"] = f"fixture_actor_{n}"
            self.assertEqual(self.submit("recover"), "missing")
        self.claims["sub"] = "fixture_actor_extra"
        self.assertEqual(self.submit("recover"), "rate_limited")
        self.assertFalse(self.tokens or self.posts)

    def test_wrong_reason_or_recreated_report_never_delivered(self):
        self.private = False
        self.assertEqual(self.submit(), "saved_pending")
        self.private = True
        self.assertEqual(self.submit("recover", reason="spam"), "waiting")
        report, _, _ = _paths(KEY, UID, DESIGN)
        self.db.put(report, {"actorUid": UID, "reason": "abuse", "details": "",
                             "createdAt": Timestamp("2026-12-28T12:00:01Z")})
        self.assertEqual(self.submit("recover"), "waiting")
        self.assertFalse(self.posts)

    def plan(self, uid=UID, design=DESIGN, reason="abuse", expired=False):
        nonce="1"*32
        return OnePrivateTest(nonce, _opaque(KEY, "one-private-test-binding", nonce, uid, design, reason),
            NOW-timedelta(minutes=10) if expired else NOW,
            NOW if expired else NOW+timedelta(minutes=10))

    def test_one_private_test_durable_exact_nonce_once(self):
        plan=self.plan()
        self.assertEqual(self.submit(test_plan=plan), "completed")
        self.assertEqual(self.db.rows[plan.path(KEY)].fields, plan.row())
        self.assertEqual(self.submit(test_plan=plan), "waiting")
        self.assertEqual(self.submit("recover", test_plan=plan), "rejected")
        self.assertEqual(len(self.posts), 1)
        self.assertEqual(len(self.tokens), 1)
        self.assertNotIn(UID, str(plan.row()))
        self.assertNotIn(DESIGN, str(plan.row()))

    def test_one_private_test_wrong_scope_expiry_and_ambiguous_never_repeat(self):
        for plan in (self.plan(uid="wrong"),self.plan(design="wrong"),
                     self.plan(reason="spam"),self.plan(expired=True)):
            self.assertEqual(self.submit(test_plan=plan),"rejected")
        self.assertFalse(self.db.commits or self.tokens)
        plan=self.plan()
        self.db.lose_ack_state=PREPARED
        self.assertEqual(self.submit(test_plan=plan),"waiting")
        self.assertEqual(self.submit(test_plan=plan),"waiting")
        self.assertFalse(self.tokens or self.posts)
        self.assertIsNotNone(self.db.rows.get(plan.path(KEY)))

    def test_target_owner_rate_is_pseudonymous_and_atomic(self):
        self.private = False
        for n in range(LIMIT_TARGET):
            self.claims["sub"] = f"fixture_target_reporter_{n}"
            self.assertEqual(self.submit(), "saved_pending")
        self.claims["sub"] = "fixture_target_reporter_extra"
        self.assertEqual(self.submit(), "rate_limited")
        self.assertIsNone(self.db.rows.get(_paths(KEY, self.claims["sub"], DESIGN)[0]))
        self.assertEqual(len(self.tokens), LIMIT_TARGET)
        for path, row in self.db.rows.items():
            if path[0] == RATE_COLLECTION:
                self.assertNotIn(OWNER, str(path)+str(row.fields))
                self.assertNotIn("fixture_target_reporter", str(path)+str(row.fields))

    def test_erased_report_retained_tombstone_never_sends_again(self):
        self.assertEqual(self.submit(), "completed")
        report, _, _ = _paths(KEY, UID, DESIGN)
        del self.db.rows[report]
        self.assertEqual(self.submit(), "waiting")
        self.assertEqual(self.submit("recover"), "waiting")
        self.assertEqual(len(self.posts), 1)

    def test_old_prepared_receipt_expires_without_retro_delivery(self):
        self.private = False
        self.assertEqual(self.submit(), "saved_pending")
        self.clock += timedelta(days=2)
        self.private = True
        self.assertEqual(self.submit("recover"), "waiting")
        self.assertFalse(self.posts)


if __name__ == "__main__":
    unittest.main()
