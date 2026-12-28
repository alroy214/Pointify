"""Offline fixture tests; no network, credentials or Firebase are used."""

import copy
import unittest
from datetime import datetime, timedelta, timezone

from firestore_server import Document, Timestamp
from report_notification_contract import PrivateModerationScope
from report_notification_delivery import (
    MAX_PER_MINUTE, MAX_INFLIGHT, LocalIngressGate, NOTICE_COLLECTION, PREFIX, PROJECT, RATE_COLLECTION,
    ingest_committed_report,
)

NOW = datetime(2026, 12, 28, 12, tzinfo=timezone.utc)
SCOPE = PrivateModerationScope(123, 456, "fixture-owner", "fixture-moderation")
UID = "fixture_reporter_private"
DESIGN = "fixture_design_private"
KEY = b"fixture-only-key-0123456789abcdef"


class SyntheticFirestore:
    prefix = PREFIX

    def __init__(self):
        self.rows = {}
        self.commits = []
        self.erasure_open = True
        self.lose_reservation_ack = False
        self.fail_finish = False

    def put_report(self, design=DESIGN, **changes):
        self.rows[("designs", design)] = Document("v1", {"ownerUid": "another_fixture", "status": "published"})
        fields = {"actorUid": UID, "reason": "abuse", "details": "", "createdAt": Timestamp(NOW.isoformat())}
        fields.update(changes)
        self.rows[("designs", design, "reports", UID)] = Document("v1", fields)

    def native_writer_open(self, tx, uid):
        assert tx and uid == UID
        return self.erasure_open

    def read(self, tx, *paths, mask=None, require_complete=False):
        assert tx and require_complete
        result = []
        for path in paths:
            row = self.rows.get(path)
            if row is not None and mask is not None:
                row = Document(row.version, {k: v for k, v in row.fields.items() if k in mask})
            result.append(row)
        return result

    def write(self, path, values, *, exists=None, version=None):
        return path, values, exists, version

    def transact(self, callback):
        outcome, writes = callback(object())
        if self.fail_finish and len(writes) == 1:
            raise RuntimeError("synthetic finish failure")
        next_rows = copy.deepcopy(self.rows)
        for path, fields, exists, version in writes:
            current = next_rows.get(path)
            assert (exists is False and current is None) or (current is not None and current.version == version)
            next_rows[path] = Document(f"tx{len(self.commits)}", copy.deepcopy(fields))
        self.rows = next_rows
        if writes:
            self.commits.append(writes)
        if self.lose_reservation_ack and len(writes) == 2:
            self.lose_reservation_ack = False
            raise OSError("synthetic ambiguous reservation ACK")
        return outcome


class ReportNotificationDeliveryTests(unittest.TestCase):
    def setUp(self):
        self.db = SyntheticFirestore()
        self.db.put_report()
        self.claims = {"iss": "https://securetoken.google.com/" + PROJECT, "aud": PROJECT,
                       "email_verified": True, "sub": UID}
        self.acquisitions = []
        self.posts = []
        self.return_private_repo = True
        self.lose_issue_ack = False
        self.erase_during_acquire = False
        self.delete_during_acquire = False

    def acquire(self, installation_id, request):
        self.acquisitions.append((installation_id, request))
        if self.erase_during_acquire:
            self.db.erasure_open = False
        if self.delete_during_acquire:
            del self.db.rows[("designs", DESIGN, "reports", UID)]
        return {"token": "ghs_fixture_fixture_fixture", "permissions": {"issues": "write"},
                "repositories": [{"id": SCOPE.repository_id, "full_name": SCOPE.full_name,
                                  "private": self.return_private_repo}]}

    def post(self, url, token, payload):
        assert url == SCOPE.issues_url and token == "ghs_fixture_fixture_fixture"
        assert any(path[0] == NOTICE_COLLECTION and row.fields["state"] == "reserved"
                   for path, row in self.db.rows.items())
        self.assertNotIn(UID, str(payload))
        self.assertNotIn(DESIGN, str(payload))
        self.assertNotIn("abuse", str(payload))
        self.posts.append(payload)
        if self.lose_issue_ack:
            raise OSError("synthetic issue received, ACK lost")
        return {**payload, "number": 1, "repository_url": SCOPE.repository_url,
                "html_url": f"https://github.com/{SCOPE.full_name}/issues/1",
                "assignees": [{"login": SCOPE.owner}]}

    def ingest(self, design=DESIGN, authorization="Bearer fixture", **kwargs):
        return ingest_committed_report(authorization, design, db=self.db, dedupe_key=KEY,
            scope=SCOPE, verify_claims=lambda _token: self.claims, acquire_token=self.acquire,
            post_issue=self.post, clock=lambda: NOW, raw_body_size=64, **kwargs)

    def test_matching_report_reserves_before_single_send_and_never_replays(self):
        self.assertEqual(self.ingest(), "delivered")
        self.assertEqual(self.ingest(), "already_reserved")
        self.assertEqual(len(self.posts), 1)
        self.assertEqual(len(self.acquisitions), 1)
        self.assertEqual([len(writes) for writes in self.db.commits], [2, 1])
        ledger = {path: row.fields for path, row in self.db.rows.items()
                  if path[0] in (NOTICE_COLLECTION, RATE_COLLECTION)}
        self.assertNotIn(UID, str(ledger))
        self.assertNotIn(DESIGN, str(ledger))
        self.assertIn("delivered", str(ledger))

    def test_auth_and_receipt_rejections_do_not_mutate_or_send(self):
        self.assertEqual(self.ingest(authorization="bad"), "rejected")
        self.assertEqual(self.ingest(design="../bad"), "rejected")
        self.claims["email_verified"] = False
        self.assertEqual(self.ingest(), "rejected")
        self.claims["email_verified"] = True
        self.claims["aud"] = "other-project"
        self.assertEqual(self.ingest(), "rejected")
        self.claims["aud"] = PROJECT
        self.db.erasure_open = False
        self.assertEqual(self.ingest(), "rejected")
        self.db.erasure_open = True
        for change in ({"actorUid": "other"}, {"details": "unexpected"}, {"reason": "invalid"}, {"extra": "fixture"},
                       {"createdAt": Timestamp((NOW - timedelta(days=2)).isoformat())}):
            self.db.put_report(**change)
            self.assertEqual(self.ingest(), "rejected")
        self.db.put_report()
        self.db.rows[("designs", DESIGN)] = Document("v1", {"ownerUid": UID, "status": "published"})
        self.assertEqual(self.ingest(), "rejected")
        self.db.put_report()
        del self.db.rows[("designs", DESIGN, "reports", UID)]
        self.assertEqual(self.ingest(), "rejected")
        self.assertEqual(self.acquisitions, [])
        self.assertEqual(self.posts, [])
        self.assertEqual(self.db.commits, [])

    def test_unknown_reservation_ack_cannot_send(self):
        self.db.lose_reservation_ack = True
        self.assertEqual(self.ingest(), "waiting")
        self.assertEqual(self.ingest(), "already_reserved")
        self.assertEqual(self.posts, [])

    def test_wrong_scope_or_lost_issue_ack_never_replays(self):
        self.return_private_repo = False
        self.assertEqual(self.ingest(), "waiting")
        self.assertFalse(self.db.commits)
        self.assertEqual(self.posts, [])
        self.db.put_report("another_design")
        self.return_private_repo = True
        self.lose_issue_ack = True
        self.assertEqual(self.ingest("another_design"), "waiting")
        self.assertEqual(self.ingest("another_design"), "already_reserved")
        self.assertEqual(len(self.posts), 1)

    def test_erasures_or_report_deletion_during_token_acquisition_prevent_reservation(self):
        self.erase_during_acquire = True
        self.assertEqual(self.ingest(), "rejected")
        self.assertEqual(self.posts, [])
        self.assertEqual(self.db.commits, [])
        self.erase_during_acquire = False
        self.db.erasure_open = True
        self.delete_during_acquire = True
        self.assertEqual(self.ingest(), "rejected")
        self.assertEqual(self.posts, [])
        self.assertEqual(self.db.commits, [])

    def test_local_ingress_limits_failed_invalid_requests_and_body_size(self):
        gate = LocalIngressGate()
        for _ in range(MAX_INFLIGHT):
            self.assertTrue(gate.acquire(1))
        self.assertEqual(self.ingest(authorization="bad", ingress_gate=gate), "rate_limited")
        self.assertFalse(gate.acquire(513))
        self.assertEqual(self.db.commits, [])
        self.assertEqual(self.acquisitions, [])
        for _ in range(MAX_INFLIGHT):
            gate.release()
        self.assertEqual(self.ingest(authorization="bad", ingress_gate=gate), "rejected")
        self.assertTrue(gate.acquire(1))
        gate.release()

    def test_finish_failure_cannot_create_another_issue(self):
        self.db.fail_finish = True
        self.assertEqual(self.ingest(), "waiting")
        self.assertEqual(self.ingest(), "already_reserved")
        self.assertEqual(len(self.posts), 1)

    def test_rate_limit_is_atomic_and_duplicates_do_not_consume_rate(self):
        for i in range(MAX_PER_MINUTE):
            target = f"design_{i}"
            self.db.put_report(target)
            self.assertEqual(self.ingest(target), "delivered")
            self.assertEqual(self.ingest(target), "already_reserved")
        self.db.put_report("excess_design")
        self.assertEqual(self.ingest("excess_design"), "rate_limited")
        self.assertEqual(len(self.posts), MAX_PER_MINUTE)


if __name__ == "__main__":
    unittest.main()
