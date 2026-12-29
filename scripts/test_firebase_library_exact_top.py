"""Synthetic complete Firestore snapshot, exact artifact and retirement tests."""
from dataclasses import replace
import json
from copy import deepcopy
from base64 import b64decode
from hashlib import sha256
from io import BytesIO
import unittest

from PIL import Image

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import (
    LibraryCoverageUnavailable, check_gallery_candidate, review_exact_public_library, review_exact_public_top_three,
    review_exact_public_top_three_snapshot,
)
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, allows_library_query
from firebase_library_source_snapshot import PrivateCatalogRow, _scan
from firebase_library_legacy_witness import _LegacyOwnerGateCache, verify_legacy_public_guest
from firebase_library_transport_scope import allows_catalog_operation
import firebase_library_legacy_assets as legacy
from firebase_library_visibility_review import _current_public_row
from firestore_server import Document, Firestore, Timestamp, decode_fields, fields, native_erasure_operation_path
from regular_firestore_contract import (
    VerifiedRegularOwner, observe_regular_first_publication, prepare_regular_first_writes, render_observed_regular,
    read_current_regular_catalog_assets,
)

UID = "SyntheticOwner"
OWNER = sha256(UID.encode()).hexdigest()
GEN = 1_740_000_000_000
CREATED = "2026-01-01T00:00:00Z"
CUTOFF = "2026-01-02T00:00:00Z"
TX = "fixture-read-only"


def date(second):
    return f"2026-01-01T00:00:{second:02d}Z"


def image(size, position):
    frame = Image.new("RGBA", (size, size))
    frame.putpixel((position, position), (255, 255, 255, 255))
    stream = BytesIO()
    frame.save(stream, format="PNG")
    return stream.getvalue()


class Store:
    prefix = PREFIX
    path = Firestore.path
    write = Firestore.write

    def __init__(self):
        self.rows = {
            ("config", "community"): Document(CREATED, {
                "enabled": True, "publicReadEnabled": True, "writesEnabled": True,
            }),
            ("config", "communityGallery"): Document(CREATED, {"enabled": True}),
            ("communityAccountErasureAccountGenerations", UID): Document(CREATED, {"createdAtMs": GEN}),
        }
        self.jobs = {}
        self.read_transactions = 0
        self.terminal = set()

    def insert_regular(self, slot, when, raw):
        stamp = Timestamp(when)
        nonce = str(slot) * 64
        design = UID + "_" + str(slot)
        head = {"schema": 1, "operationId": nonce, "committedAt": stamp}
        self.rows[("designs", design)] = Document(when, {
            "ownerUid": UID, "slot": str(slot), "status": "published", "version": 1, "hasImage": False,
            "publishedAt": stamp, "updatedAt": stamp, "createdAt": Timestamp(CREATED),
            "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216, "size": 24,
                        "stroke": 1, "opacity": .9, "x": .25, "y": .3},
        })
        self.rows[("regularGalleryHeads", design)] = Document(when, head)
        self.rows[("regularGalleryOperations", nonce)] = Document(when, head | {"designId": design, "action": "publish"})
        actor = VerifiedRegularOwner(UID, 1760000000, True)
        inputs = {"slot": slot, "candidate_nonce": nonce, "enabled": True}
        snapshot = observe_regular_first_publication(self, TX, actor, **inputs)
        rendered = render_observed_regular(snapshot, render_png=lambda *a, **k: raw, enabled=True)
        writes = prepare_regular_first_writes(self, TX, actor, rendered, stable_slot_candidate=str(slot + 5) * 64, **inputs)
        for write in writes:
            assert write["currentDocument"] == {"exists": False}
            document = write["update"]
            name = tuple(document["name"].split("/documents/", 1)[1].split("/", 1))
            assert name not in self.rows
            self.rows[name] = Document(date(59), decode_fields(document["fields"]))

    def insert_expert(self, index, when, raw):
        job = OWNER + "-fixture" + str(index)
        ident = sha256(job.encode()).hexdigest()
        self.jobs[ident] = (job, {"status": "published", "owner": OWNER, "publicationId": ident})
        self.rows[("expertV2PrivateReviews", job)] = Document(when, {"ownerUid": UID})
        key = "expertV2PublicMedia", ident
        self.rows[key] = Document(when, {
            "status": "published", "ownerKey": OWNER, "publishedAt": Timestamp(when),
            "mime": "image/png", "hotspotX": .25, "hotspotY": .5, "publicationVisibility": "visible",
            "payload": raw, "sha256": sha256(raw).hexdigest(),
        })
        return key

    def read(self, tx, *paths, mask=None, require_complete):
        assert tx == TX and require_complete
        rows = [self.rows.get(path) for path in paths]
        return [row if row is None or mask is None
                else Document(row.version, {k: v for k, v in row.fields.items() if k in mask}) for row in rows]

    def request(self, method, suffix, body):
        assert (method, suffix, body["transaction"]) == ("POST", ":runQuery", TX)
        query = body["structuredQuery"]
        collection = query["from"][0]["collectionId"]
        if collection == "expertV2TrustedJobs":
            assert allows_catalog_operation(method, suffix, body)
            query_filter = query["where"]["fieldFilter"]
            ids = ([query_filter["value"]["stringValue"]] if query_filter["op"] == "EQUAL"
                   else [value["stringValue"] for value in query_filter["value"]["arrayValue"]["values"]])
            result = [{"readTime": CUTOFF, "document": {"name": self.path((collection, job)), "fields": fields(value)}}
                      for ident in ids if ident in self.jobs for job, value in [self.jobs[ident]]]
            return result or [{"readTime": CUTOFF}]
        assert allows_library_query(body)
        selected = set(COLLECTIONS[collection][1])
        after = query.get("startAt", {"values": [{"referenceValue": ""}]})["values"][0]["referenceValue"]
        found = [
            {"readTime": CUTOFF, "document": {"name": self.path(key), "createTime": CREATED,
              "updateTime": row.version, "fields": fields({k: v for k, v in row.fields.items() if k in selected})}}
            for key, row in sorted(self.rows.items()) if key[0] == collection
            and row.fields["status"] == "published" and self.path(key) > after
        ]
        if not found:
            self.terminal.add(collection)
            return [{"readTime": CUTOFF}]
        return found

    def transact(self, callback, *, read_only):
        assert read_only is True
        self.read_transactions += 1
        value, writes = callback(TX)
        assert writes == []
        return value


def populated():
    db = Store()
    r1, r2 = image(100, 4), image(100, 5)
    e1, e2 = image(42, 10), image(72, 12)
    db.insert_regular(1, date(20), r1)
    db.insert_regular(2, date(10), r2)
    first = db.insert_expert(1, date(30), e1)
    second = db.insert_expert(2, date(15), e2)
    return db, first, second, (e1, r1, e2, r2)


def run(db):
    return review_exact_public_top_three(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)


def snapshot(db):
    return review_exact_public_top_three_snapshot(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)


class GalleryCandidateFreshnessTest(unittest.TestCase):
    def test_positive_same_snapshot_matches_then_known_applied_is_noop(self):
        db, _, _, _ = populated()
        staged = snapshot(db)
        decision, proof = check_gallery_candidate(staged, lambda: snapshot(db))
        self.assertEqual("match_for_review", decision)
        self.assertRegex(proof, r"^[a-f0-9]{64}$")
        self.assertEqual(("unchanged", proof), check_gallery_candidate(
            staged, lambda: snapshot(db), applied_proof=proof,
        ))

    def test_same_winner_bytes_and_public_metadata_but_changed_revision_demands_rebuild(self):
        db, first, _, _ = populated()
        staged = snapshot(db)
        row = db.rows[first]
        db.rows[first] = Document(date(59), row.fields)
        current = snapshot(db)
        self.assertEqual(staged.items, current.items)
        self.assertNotEqual(staged.winner_revisions, current.winner_revisions)
        self.assertEqual(("rebuild", None), check_gallery_candidate(staged, lambda: current))

    def test_hide_after_matching_and_older_event_cannot_replace_newer_order(self):
        db, first, _, expected = populated()
        before_hide = snapshot(db)
        self.assertEqual("match_for_review", check_gallery_candidate(before_hide, lambda: snapshot(db))[0])
        row = db.rows[first]
        db.rows[first] = Document(date(59), row.fields | {"publicationVisibility": "hidden"})
        after_hide = snapshot(db)
        self.assertEqual(expected[1:], tuple(item.png for item in after_hide.items))
        self.assertEqual(("rebuild", None), check_gallery_candidate(before_hide, lambda: after_hide))
        _, newer_applied = check_gallery_candidate(after_hide, lambda: snapshot(db))
        # Repeat an older wake: its staged old result remains superseded by fresh authoritative state.
        self.assertEqual(("rebuild", None), check_gallery_candidate(
            before_hide, lambda: snapshot(db), applied_proof=newer_applied,
        ))
        self.assertEqual(("unchanged", newer_applied), check_gallery_candidate(
            after_hide, lambda: snapshot(db), applied_proof=newer_applied,
        ))

    def test_missing_media_or_malformed_observation_preserves_previous_state(self):
        db, first, _, _ = populated()
        plan = snapshot(db)
        _, already_applied = check_gallery_candidate(plan, lambda: snapshot(db))
        row = db.rows[first]
        db.rows[first] = Document(row.version, {k: v for k, v in row.fields.items() if k != "payload"})
        self.assertEqual(("preserve", None), check_gallery_candidate(
            plan, lambda: snapshot(db), applied_proof=already_applied,
        ))
        self.assertEqual(("preserve", None), check_gallery_candidate(
            plan, lambda: replace(plan, winner_revisions=()), applied_proof=already_applied,
        ))
        forged = replace(plan.items[0], png=b"not the reviewed stored bytes")
        self.assertEqual(("preserve", None), check_gallery_candidate(
            plan, lambda: replace(plan, items=(forged, *plan.items[1:])), applied_proof=already_applied,
        ))


class ExactTopTest(unittest.TestCase):
    def test_public_slot_title_is_shared_by_top_three_and_full_library(self):
        db, _, _, _ = populated()
        key = "designs", UID + "_1"
        row = db.rows[key]
        baseline = snapshot(db)
        for title, expected_caption in (
            ("Pointer 1", "Pointer 1"),
            ("Pointer 2", "Vector"),
            ("Private editor text", "Vector"),
            ("Pointer 1\n", "Vector"),
        ):
            with self.subTest(title=title):
                db.rows[key] = Document(row.version, row.fields | {"title": title})
                current = snapshot(db)
                regular, _, assets = review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)
                match = next(item for item in current.items if item.kind == "vector")
                self.assertEqual(expected_caption, match.caption)
                entry = next(item for item in regular["rows"] if item["row"]["stem"] == match.stem)
                self.assertEqual(expected_caption, entry["row"]["caption"])
                self.assertEqual(baseline.items[1].profile, assets[match.stem + ".pointify"])
                self.assertEqual(baseline.items[1].png, assets[match.stem + ".png"])
                self.assertEqual("rebuild" if title == "Pointer 1" else "match_for_review",
                                 check_gallery_candidate(baseline, lambda: current)[0])

    def test_mixed_rank_terminal_proof_and_verbatim_png(self):
        db, _, _, expected = populated()
        rows = run(db)
        self.assertEqual(1, db.read_transactions)
        self.assertEqual(set(COLLECTIONS), db.terminal)
        self.assertEqual(["expert", "vector", "expert"], [row.kind for row in rows])
        self.assertEqual(["30", "20", "15"], [row.published_at[17:19] for row in rows])
        self.assertEqual(expected[:3], tuple(row.png for row in rows))
        self.assertEqual(expected[0], b64decode(json.loads(rows[0].profile)["image"], validate=True))
        self.assertEqual(42, Image.open(BytesIO(rows[0].png)).width)  # never resized
        stored = [row.fields["profile"] for key, row in db.rows.items() if key[0] == "regularGalleryCanonicalProfile"]
        self.assertTrue(any(rows[1].profile is value for value in stored))
        self.assertTrue(all(UID not in row.stem for row in rows))

    def test_full_library_uses_one_complete_mixed_witness_and_exact_payloads(self):
        db, first, _, expected = populated()
        regular, expert, payloads = review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)
        self.assertEqual(1, db.read_transactions)
        self.assertEqual(set(COLLECTIONS), db.terminal)
        self.assertTrue(regular["complete"] and expert["complete"])
        self.assertEqual(regular["revision"], expert["revision"])
        self.assertEqual(8, len(payloads))
        for index, entry in enumerate(expert["rows"]):
            stem = entry["row"]["stem"]
            png, profile = payloads[stem + ".png"], payloads[stem + ".pointify"]
            self.assertEqual(expected[index * 2], png)
            self.assertEqual(png, b64decode(json.loads(profile)["image"], validate=True))
            self.assertEqual(entry["pngDigest"], sha256(png).hexdigest())
            self.assertEqual(entry["profileDigest"], sha256(profile).hexdigest())
        for index, entry in enumerate(regular["rows"]):
            stem = entry["row"]["stem"]
            self.assertEqual(expected[index * 2 + 1], payloads[stem + ".png"])
            self.assertNotIn(UID, json.dumps(entry))
        row = db.rows[first]
        db.rows[first] = Document(date(59), row.fields | {"publicationVisibility": "hidden"})
        next_regular, next_expert, next_payloads = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
        )
        self.assertEqual(6, len(next_payloads))
        self.assertEqual(1, len(next_expert["rows"]))
        self.assertNotEqual(regular["revision"], next_regular["revision"])


    def test_exact_expert_attribution_batches_reduce_query_and_review_round_trips(self):
        db, _, _, expected = populated()
        for index in range(3, 7):
            db.insert_expert(index, date(12 - index), expected[0])
        request, read = db.request, db.read
        query_sizes, review_sizes = [], []

        def request_checked(method, suffix, body):
            query = body["structuredQuery"]
            if query["from"][0]["collectionId"] == "expertV2TrustedJobs":
                self.assertTrue(allows_catalog_operation(method, suffix, body))
                self.assertEqual(query["where"]["fieldFilter"]["op"], "IN")
                count = len(query["where"]["fieldFilter"]["value"]["arrayValue"]["values"])
                query_sizes.append(count)
                self.assertEqual(query["limit"], 2 * count)
                for change in ("extra_field", "duplicate", "bad_limit", "wrong_collection", "upper", "without_tx", "too_many"):
                    candidate = deepcopy(body)
                    target = candidate["structuredQuery"]
                    members = target["where"]["fieldFilter"]["value"]["arrayValue"]["values"]
                    if change == "extra_field":
                        target["select"]["fields"].append({"fieldPath": "payload"})
                    elif change == "duplicate":
                        members[1] = members[0]
                    elif change == "bad_limit":
                        target["limit"] += 1
                    elif change == "wrong_collection":
                        target["from"][0]["collectionId"] = "users"
                    elif change == "upper":
                        members[0] = {"stringValue": "A" * 64}
                    elif change == "without_tx":
                        del candidate["transaction"]
                    else:
                        members.extend({"stringValue": f"{i:064x}"} for i in range(9))
                        target["limit"] = 2 * len(members)
                    self.assertFalse(allows_catalog_operation(method, suffix, candidate))
            return request(method, suffix, body)

        def read_checked(tx, *paths, mask=None, require_complete):
            if paths and paths[0][0] == "expertV2PrivateReviews":
                self.assertEqual(mask, ["ownerUid"])
                self.assertTrue(require_complete)
                self.assertTrue(allows_catalog_operation("POST", ":batchGet", {
                    "transaction": tx, "documents": [db.path(path) for path in paths],
                    "mask": {"fieldPaths": mask},
                }))
                review_sizes.append(len(paths))
            return read(tx, *paths, mask=mask, require_complete=require_complete)

        db.request, db.read = request_checked, read_checked
        result = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, discovery_factory=lambda: db,
        )
        self.assertEqual(6, len(result[1]["rows"]))
        self.assertEqual([6], query_sizes)
        self.assertEqual([6], review_sizes)

    def test_exact_batched_attribution_rejects_duplicate_and_unexpected_results(self):
        for kind in ("duplicate", "unexpected", "unattested"):
            db, _, _, _ = populated()
            request = db.request

            def corrupt(method, suffix, body):
                rows = request(method, suffix, body)
                if body["structuredQuery"]["from"][0]["collectionId"] != "expertV2TrustedJobs":
                    return rows
                rows = deepcopy(rows)
                if kind == "duplicate":
                    return rows + [rows[0]]
                if kind == "unexpected":
                    rows[0]["document"]["fields"]["publicationId"] = {"stringValue": "c" * 64}
                else:
                    del rows[0]["readTime"]
                return rows

            db.request = corrupt
            with self.subTest(kind=kind), self.assertRaises(Unavailable):
                review_exact_public_library(
                    db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, discovery_factory=lambda: db,
                )

    def test_full_expert_reads_six_current_rows_in_three_pairs(self):
        from urllib.error import URLError
        from firebase_library_exact_top import EXPERT_MEDIA_MASK
        from firestore_server import FirestoreError
        from firebase_library_transport_scope import allows_catalog_operation
        db, _, _, expected = populated()
        for index in range(3, 7):
            db.insert_expert(index, date(12 - index), expected[0])
        original = db.read
        counts, paths_read = [], []
        fail = [None]
        singleton_fail = [None]

        def read(tx, *paths, mask=None, require_complete):
            if all(path[0] == "expertV2PublicMedia" for path in paths) and "payload" in (mask or ()):
                counts.append(len(paths))
                paths_read.append(paths)
                self.assertEqual(TX, tx)
                self.assertEqual(list(EXPERT_MEDIA_MASK), mask)
                self.assertIs(True, require_complete)
                self.assertTrue(allows_catalog_operation("POST", ":batchGet", {
                    "transaction": tx,
                    "documents": [db.prefix + "/" + "/".join(path) for path in paths],
                    "mask": {"fieldPaths": mask},
                }))
                if len(paths) > 1 and fail[0]:
                    raise fail[0]
                if len(paths) == 1 and singleton_fail[0]:
                    raise singleton_fail[0]
            return original(tx, *paths, mask=mask, require_complete=require_complete)

        def review():
            return review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)

        db.read = read
        result = review()
        self.assertEqual(6, len(result[1]["rows"]))
        self.assertEqual([2, 2, 2], counts)
        pairs = list(paths_read)
        for error in (FirestoreError("READ_CAP"),
                      FirestoreError("DEADLINE_EXCEEDED", deadline_origin="upstream-http")):
            counts.clear()
            paths_read.clear()
            fail[0] = error
            self.assertEqual(result, review())
            self.assertEqual([2, 1, 1] * 3, counts)
            self.assertEqual([part for pair in pairs for part in (pair, (pair[0],), (pair[1],))], paths_read)
        for error, origin in (
            (FirestoreError("DEADLINE_EXCEEDED"), "unknown"),
            (FirestoreError("DEADLINE_EXCEEDED", deadline_origin="local-budget"), "local-budget"),
            (FirestoreError("DEADLINE_EXCEEDED", deadline_origin="private-origin"), "unknown"),
            (TimeoutError("private-socket"), "socket-timeout"),
            (URLError(TimeoutError("private-socket")), "socket-timeout"),
        ):
            with self.subTest(origin=origin):
                counts.clear()
                paths_read.clear()
                fail[0] = error
                notes = []
                with self.assertLogs("firebase_library_exact_top", level="WARNING") as logs:
                    with self.assertRaises(Unavailable):
                        review_exact_public_library(
                            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                            note=lambda phase, reason=None: notes.append((phase, reason)),
                        )
                self.assertEqual([2], counts)
                self.assertEqual(pairs[:1], paths_read)
                self.assertIn((None, "read-timeout"), notes)
                self.assertEqual(1, len(logs.output))
                self.assertIn("deadline-origin=" + origin, logs.output[0])
                self.assertNotIn("private-", logs.output[0])
        counts.clear()
        paths_read.clear()
        fail[0] = FirestoreError("DEADLINE_EXCEEDED", deadline_origin="upstream-http")
        singleton_fail[0] = FirestoreError("DEADLINE_EXCEEDED", deadline_origin="upstream-http")
        with self.assertRaises(Unavailable):
            review()
        self.assertEqual([2, 1], counts)
        self.assertEqual([pairs[0], (pairs[0][0],)], paths_read)

    def test_failed_library_timing_is_coarse_and_does_not_add_reads_or_leak_identity(self):
        from firebase_library_exact_top import EXPERT_MEDIA_MASK, WHOLE_LIBRARY_SECONDS
        from firestore_server import FirestoreError

        for fallback in (False, True):
            with self.subTest(fallback=fallback):
                db, first, second, _ = populated()
                request, read = db.request, db.read
                elapsed = [0]
                db.read_deadline = 40  # Preserve the original privileged cutoff in the combined fixture.
                counts = []

                def timed_request(method, suffix, body):
                    # Model cumulative source-review time without extending the deadline.
                    elapsed[0] = max(elapsed[0], WHOLE_LIBRARY_SECONDS - 5)
                    return request(method, suffix, body)

                def timed_read(tx, *paths, mask=None, require_complete):
                    if all(path[0] == "expertV2PublicMedia" for path in paths) and "payload" in (mask or ()):
                        self.assertEqual(TX, tx)
                        self.assertIs(True, require_complete)
                        self.assertEqual(list(EXPERT_MEDIA_MASK), mask)
                        counts.append(len(paths))
                        if fallback and len(paths) > 1:
                            elapsed[0] += 1
                            raise FirestoreError("READ_CAP")
                        elapsed[0] += 3 if fallback else 4
                        raise FirestoreError("DEADLINE_EXCEEDED")
                    return read(tx, *paths, mask=mask, require_complete=require_complete)

                db.request, db.read = timed_request, timed_read
                with self.assertLogs("firebase_library_exact_top", level="WARNING") as logs:
                    with self.assertRaises(Unavailable):
                        review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: elapsed[0])
                self.assertEqual([2, 1] if fallback else [2], counts)
                self.assertEqual(1, len(logs.output))
                message = logs.output[0]
                self.assertIn("last=expert-singleton" if fallback else "last=expert-batch", message)
                self.assertIn("remaining-at-start=4to10s remaining-now=1to4s", message)
                self.assertIn("source-review=ge20s/1", message)
                self.assertIn("privileged-remaining-now=zero", message)
                self.assertIn("expert-singleton=1to4s/1" if fallback else "expert-singleton=zero/0", message)
                for private in (UID, OWNER, first[1], second[1], TX, CUTOFF):
                    self.assertNotIn(private, message)

    def test_timing_clock_failure_preserves_original_transport_error(self):
        from unittest.mock import Mock
        from firebase_library_exact_top import _LibraryReadTiming
        from firestore_server import FirestoreError

        for samples in ([RuntimeError("clock")], [0, RuntimeError("clock")]):
            timing = _LibraryReadTiming(Mock(side_effect=samples), 45)
            expected = FirestoreError("READ_CAP")
            with self.assertRaises(FirestoreError) as result:
                with timing.measure("expert-batch"):
                    raise expected
            self.assertIs(expected, result.exception)

    def test_successful_library_read_emits_no_failure_timing(self):
        db, _, _, _ = populated()
        with self.assertNoLogs("firebase_library_exact_top", level="WARNING"):
            regular, expert, assets = review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)
        self.assertEqual(2, len(regular["rows"]))
        self.assertEqual(2, len(expert["rows"]))
        self.assertEqual(8, len(assets))

    def test_guest_barrier_runs_current_scale_in_one_bounded_wave(self):
        from threading import Barrier
        from firebase_library_exact_top import _guest_barrier
        from time import monotonic
        independent = Barrier(6, timeout=2)
        regular = tuple("regular-" + str(n) for n in range(3))
        expert = tuple("expert-" + str(n) for n in range(3))

        def guest(ident):
            independent.wait()
            return ident.encode("ascii")

        first, second = _guest_barrier(regular, expert, guest, guest, lambda: None, deadline=monotonic() + 2)
        self.assertEqual({key: key.encode("ascii") for key in regular}, first)
        self.assertEqual({key: key.encode("ascii") for key in expert}, second)

    def test_guest_read_deadline_does_not_wait_for_running_worker_or_replace_it(self):
        from concurrent.futures import ThreadPoolExecutor
        from threading import BoundedSemaphore, Event
        from time import monotonic
        from unittest.mock import patch
        import firebase_library_exact_top as library

        entered, release = Event(), Event()
        slots = BoundedSemaphore(1)

        def slow_guest(_ident):
            entered.set()
            release.wait(2)
            return b"synthetic"

        with ThreadPoolExecutor(max_workers=1) as pool:
            with patch.object(library, "_GUEST_POOL", pool), patch.object(library, "_GUEST_CAPACITY", slots):
                try:
                    started = monotonic()
                    with self.assertRaises(library._LibraryWallDeadline):
                        library._guest_barrier((), ("one",), None, slow_guest, lambda: None,
                                               deadline=started + 0.1)
                    self.assertTrue(entered.is_set())
                    self.assertLess(monotonic() - started, 1)
                    with self.assertRaises(library._LibraryGuestWorkerFailure):
                        library._guest_barrier((), ("two",), None, slow_guest, lambda: None,
                                               deadline=monotonic() + 1)
                finally:
                    release.set()
                    pool.shutdown(wait=True)
                self.assertTrue(slots.acquire(blocking=False))
                slots.release()

    def test_guest_transport_context_never_renews_or_allows_writes(self):
        from unittest.mock import MagicMock, patch
        from firestore_server import FirestoreError, gallery_deadline_scope, gallery_read_deadline
        elapsed = [100]
        db = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic")
        reply = MagicMock()
        reply.__enter__.return_value = reply
        reply.read1.side_effect = [b"{}", b""]
        with patch("firestore_server.monotonic", side_effect=lambda: elapsed[0]), \
                patch("firestore_server.urlopen", return_value=reply) as opener:
            with gallery_deadline_scope(105):
                elapsed[0] = 103
                with gallery_deadline_scope(999):
                    self.assertEqual(105, gallery_read_deadline())
                    self.assertEqual({}, db.request("POST", ":beginTransaction", {"options": {"readOnly": {}}}))
                    self.assertEqual(2, opener.call_args.kwargs["timeout"])
                    with self.assertRaises(FirestoreError) as denied:
                        db.request("POST", ":commit", {"writes": []})
                    self.assertEqual("READ_SCOPE", denied.exception.code)
                    elapsed[0] = 105
                    with self.assertRaises(FirestoreError) as expired:
                        db.request("POST", ":rollback", {"transaction": "synthetic"})
                    self.assertEqual("DEADLINE_EXCEEDED", expired.exception.code)
                    self.assertEqual("local-budget", expired.exception.deadline_origin)
                self.assertEqual(1, opener.call_count)
            self.assertIsNone(gallery_read_deadline())

    def test_guest_transport_discards_body_that_arrives_after_deadline(self):
        from unittest.mock import MagicMock, patch
        from firestore_server import FirestoreError, gallery_deadline_scope
        elapsed = [100]
        db = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic")
        reply = MagicMock()
        reply.__enter__.return_value = reply

        def late_chunk(_size):
            elapsed[0] = 106
            return b"{}"

        reply.read1.side_effect = late_chunk
        with patch("firestore_server.monotonic", side_effect=lambda: elapsed[0]), \
                patch("firestore_server.urlopen", return_value=reply):
            with gallery_deadline_scope(105), self.assertRaises(FirestoreError) as expired:
                db.request("POST", ":batchGet", {"transaction": "synthetic"})
            self.assertEqual("DEADLINE_EXCEEDED", expired.exception.code)
            self.assertEqual("local-budget", expired.exception.deadline_origin)

    def test_http_deadline_origin_requires_typed_status_and_redacts_body(self):
        from urllib.error import HTTPError
        from unittest.mock import patch
        from firestore_server import FirestoreError

        db = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic", read_deadline=105)
        for payload, code, origin in (
            ({"status": "DEADLINE_EXCEEDED", "message": "private-http"}, "DEADLINE_EXCEEDED", "upstream-http"),
            ({"message": "private-http"}, "504", "unknown"),
            ({"status": "INTERNAL", "message": "private-http"}, "INTERNAL", "unknown"),
        ):
            with self.subTest(code=code):
                response = HTTPError("https://firestore.googleapis.com/synthetic", 504, "private-http", {},
                                     BytesIO(json.dumps({"error": payload}).encode()))
                with patch("firestore_server.monotonic", return_value=100), \
                        patch("firestore_server.urlopen", side_effect=response) as opener:
                    with self.assertRaises(FirestoreError) as raised:
                        db.request("POST", ":batchGet", {"transaction": TX})
                self.assertEqual(1, opener.call_count)
                self.assertEqual(code, raised.exception.code)
                self.assertEqual(origin, raised.exception.deadline_origin)
                self.assertNotIn("private-http", str(raised.exception))

        elapsed = [100]

        class LateReply(BytesIO):
            def read(self, *args):
                elapsed[0] = 106
                return super().read(*args)

        response = HTTPError("https://firestore.googleapis.com/synthetic", 504, "private-http", {},
                             LateReply(b'{"error":{"status":"DEADLINE_EXCEEDED"}}'))
        with patch("firestore_server.monotonic", side_effect=lambda: elapsed[0]), \
                patch("firestore_server.urlopen", side_effect=response):
            with self.assertRaises(FirestoreError) as raised:
                db.request("POST", ":batchGet", {"transaction": TX})
        self.assertEqual("DEADLINE_EXCEEDED", raised.exception.code)
        self.assertEqual("local-budget", raised.exception.deadline_origin)

    def test_expert_first_transport_failure_has_fixed_stage_and_reason(self):
        from urllib.error import URLError
        for location, error, phase, reason in (
            ("query", URLError(TimeoutError("synthetic")), "expert-attribution-query", "read-timeout"),
            ("review", TimeoutError("synthetic"), "expert-private-review", "read-timeout"),
            ("gate", OSError("synthetic"), "expert-owner-gate", "backend-transport"),
        ):
            with self.subTest(location=location):
                db = Store()
                db.insert_expert(1, date(30), image(42, 10))
                request, read = db.request, db.read
                active, observed = [None], []

                def note(stage, detail=None):
                    if stage is not None:
                        active[0] = stage
                    if detail is not None:
                        observed.append((active[0], detail))

                def request_failure(method, suffix, body):
                    if location == "query" and body["structuredQuery"]["from"][0]["collectionId"] == "expertV2TrustedJobs":
                        raise error
                    return request(method, suffix, body)

                def read_failure(tx, *paths, **kwargs):
                    if location == "review" and paths[0][0] == "expertV2PrivateReviews":
                        raise error
                    if location == "gate" and paths[0][0] == "communityAccountErasureAccountGenerations":
                        raise error
                    return read(tx, *paths, **kwargs)

                db.request, db.read = request_failure, read_failure
                with self.assertRaises(Unavailable):
                    review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, note=note)
                self.assertEqual([(phase, reason)], observed)

    def test_catalog_read_rollback_transport_cannot_mask_first_failure(self):
        from unittest.mock import patch
        from firestore_server import FirestoreError

        def fail(_tx):
            raise FirestoreError("PERMISSION_DENIED")

        db = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic",
                       read_deadline=100, catalog_snapshot=True)
        with patch.object(db, "request", side_effect=[{"transaction": "tx"}, OSError("cleanup")]):
            with self.assertRaises(FirestoreError) as first:
                db.transact(fail, read_only=True)
            self.assertEqual("PERMISSION_DENIED", first.exception.code)
        with patch.object(db, "request", side_effect=[{"transaction": "tx"}, OSError("cleanup")]):
            with self.assertRaises(OSError):
                db.transact(fail, read_only=False)

    def test_guest_barrier_diagnostics_distinguish_wall_gap_and_bad_public_evidence(self):
        for failure, phase, reason in (
            ("time", "guest-after", "library-wall-deadline"),
            ("unexpected", "guest-after", "guest-worker-failed"),
            ("missing", "expert-visibility-proof", "guest-proof-mismatch"),
        ):
            with self.subTest(failure=failure):
                db, _, second, _ = populated()
                row = db.rows[second]
                fields_without_date = {key: val for key, val in row.fields.items() if key != "publishedAt"}
                db.rows[second] = Document(row.version, fields_without_date)
                elapsed = [0]
                active = ["init"]
                observed = []

                def note(stage, detail=None):
                    if stage is not None:
                        active[0] = stage
                    if detail is not None:
                        observed.append((active[0], detail))

                def guest(ident):
                    self.assertEqual(ident, second[1])
                    if db.read_transactions == 2:
                        if failure == "unexpected":
                            raise RuntimeError("synthetic private value must be ignored")
                        if failure == "missing":
                            raise Unavailable()
                        elapsed[0] = 50
                    return row.fields["payload"]

                with self.assertRaises(Unavailable):
                    review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: elapsed[0],
                                                expert_guest_read=guest, discovery_factory=lambda: db, note=note)
                self.assertEqual([(phase, reason)], observed)

    def test_final_guest_barrier_has_bounded_margin_without_extra_reads(self):
        for completed_at in (46, 50, 51):
            with self.subTest(completed_at=completed_at):
                db, _, second, _ = populated()
                row = db.rows[second]
                fields_without_date = {key: value for key, value in row.fields.items() if key != "publishedAt"}
                db.rows[second] = Document(row.version, fields_without_date)
                elapsed, calls, notes = [0], [], []

                def guest(ident):
                    self.assertEqual(second[1], ident)
                    calls.append(db.read_transactions)
                    if db.read_transactions == 2:
                        elapsed[0] = completed_at
                    return row.fields["payload"]

                def review():
                    return review_exact_public_library(
                        db, cutoff=CUTOFF, enabled=True, clock=lambda: elapsed[0],
                        expert_guest_read=guest, discovery_factory=lambda: db,
                        note=lambda phase, reason=None: notes.append(reason) if reason else None,
                    )

                if completed_at < 50:
                    _, expert, assets = review()
                    self.assertEqual(2, len(expert["rows"]))
                    self.assertTrue(assets)
                    self.assertEqual([], notes)
                else:
                    with self.assertRaises(Unavailable):
                        review()
                    self.assertEqual(["library-wall-deadline"], notes)
                self.assertEqual([1, 2], calls)
                self.assertEqual(2, db.read_transactions)

    def test_bracketed_full_library_rejects_changes_and_keeps_guest_outside(self):
        for outcome in ("current", "asset-changed", "version-changed", "owner-changed", "guest-denied"):
            with self.subTest(outcome=outcome):
                db, _, second, expected = populated()
                item = db.rows[second]
                old = dict(item.fields)
                del old["publishedAt"]
                db.rows[second] = Document(item.version, old)
                transaction = db.transact
                snapshot_active = False
                guest_calls = []
                exact_metadata_reads = []
                normal_read = db.read

                def marked_transact(callback, *, read_only):
                    nonlocal snapshot_active
                    snapshot_active = True
                    try:
                        return transaction(callback, read_only=read_only)
                    finally:
                        snapshot_active = False

                def observed_read(tx, *parts, mask=None, require_complete):
                    if all(path[0] == "expertV2PublicMedia" for path in parts) and "payload" not in (mask or ()):
                        exact_metadata_reads.append(parts)
                    return normal_read(tx, *parts, mask=mask, require_complete=require_complete)

                def guest(ident):
                    self.assertFalse(snapshot_active)
                    self.assertEqual(second[1], ident)
                    guest_calls.append(db.read_transactions)
                    if len(guest_calls) == 1:
                        if outcome == "asset-changed":
                            raw = expected[0]
                            db.rows[second] = Document(date(58), old | {"payload": raw, "sha256": sha256(raw).hexdigest()})
                        if outcome == "version-changed":
                            db.rows[second] = Document(date(58), old)
                        if outcome == "owner-changed":
                            job, _ = db.jobs[ident]
                            db.rows[("expertV2PrivateReviews", job)] = Document(date(58), {"ownerUid": "NotThisOwner"})
                    if outcome == "guest-denied" and len(guest_calls) == 2:
                        raise Unavailable()
                    return old["payload"]

                db.transact = marked_transact
                db.read = observed_read

                def review():
                    return review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                                       expert_guest_read=guest, discovery_factory=lambda: db)

                if outcome == "current":
                    self.assertEqual(2, len(review()[1]["rows"]))
                    self.assertEqual([1, 2], guest_calls)
                else:
                    with self.assertRaises(Unavailable):
                        review()
                self.assertEqual(2, db.read_transactions)
                self.assertEqual([], exact_metadata_reads)

    def test_bracketed_legacy_regular_joins_sidecar_and_rechecks_visibility(self):
        for action in ("none", "guest-version-change", "canonical-retirement"):
            with self.subTest(action=action):
                db, _, _, expected = populated()
                key = ("designs", UID + "_1")
                del db.rows[("regularGalleryHeads", key[1])]
                stable = sha256(("pointify-regular-private-slot-v1\n" + key[1]).encode("ascii")).hexdigest()
                db.rows.pop(("regularGalleryStableSlots", stable), None)
                row = db.rows[key]
                guest_fields = {k: row.fields[k] for k in COLLECTIONS["designs"][1] if k in row.fields}
                gesture = []
                legacy_link_reads = []
                previous_read = db.read

                def read(tx, *paths, mask=None, require_complete):
                    if len(paths) > 1 and all(p[0] in ("regularGalleryHeads", "regularGalleryStableSlots") for p in paths):
                        legacy_link_reads.append((db.read_transactions, len(paths)))
                    return previous_read(tx, *paths, mask=mask, require_complete=require_complete)

                def guest(ident):
                    self.assertEqual(key[1], ident)
                    gesture.append(db.read_transactions)
                    if action == "canonical-retirement" and len(gesture) == 1:
                        db.rows[("communityVectorAccountVisibility", UID)] = Document(date(59), {"state": "hidden"})
                    return {"name": f"{PREFIX}/designs/{ident}", "fields": fields(guest_fields), "createTime": CREATED,
                            "updateTime": date(59) if action == "guest-version-change" and len(gesture) == 2 else row.version}

                def assets(_db, tx, witnesses):
                    self.assertEqual(TX, tx)
                    witness, = witnesses
                    self.assertEqual(key[1], witness.source_id)
                    raw = expected[0]
                    return ({"visibility": "current", "png": raw, "pngSha256": sha256(raw).hexdigest(),
                             "profile": witness.profile, "profileSha256": witness.profile_sha256,
                             "descriptor": {"kind": "vector", "stem": "cursor-" + "a" * 64, "caption": "Vector",
                                            "publishedAt": row.fields["publishedAt"].value.replace("Z", ".000000000Z")}},)

                db.read = read
                fn = lambda: review_exact_public_library(
                    db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, guest_read=guest,
                    read_legacy_asset_batch=assets, discovery_factory=lambda: db,
                )
                if action == "guest-version-change":
                    with self.assertRaises(Unavailable):
                        fn()
                else:
                    self.assertEqual(0 if action == "canonical-retirement" else 2, len(fn()[0]["rows"]))
                self.assertEqual([1] if action == "canonical-retirement" else [1, 2], gesture)
                self.assertEqual([(1, 4), (2, 4)], legacy_link_reads)

    def test_bounded_legacy_library_requires_all_immutable_sidecars_and_guest_barriers(self):
        for total, fault in ((4, None), (6, None), (7, None), (6, "missing-sidecar"),
                             (6, "changed-guest"), (6, "deadline")):
            with self.subTest(total=total, fault=fault):
                db = Store()
                originals, guests, batches, calls = {}, {}, [], []
                owner_gate_calls = []
                for index in range(1, total + 1):
                    ident = f"{UID}_{index}"
                    when = date(index)
                    source = {"ownerUid": UID, "status": "published", "version": 1, "hasImage": False,
                              "publishedAt": Timestamp(when),
                              "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216, "size": 24 + index,
                                          "stroke": 1, "opacity": .9, "x": .25, "y": .3}}
                    key = "designs", ident
                    db.rows[key] = Document(when, source)
                    guests[ident] = {"name": db.path(key), "fields": fields(source),
                                     "createTime": CREATED, "updateTime": when}
                    record = PrivateCatalogRow(db.path(key), when, CREATED, source["publishedAt"].value, source)
                    witness = verify_legacy_public_guest(record, guest_read=guests.get)
                    png = image(100, index)
                    originals[sha256(png).hexdigest()] = png
                    if not (fault == "missing-sidecar" and index == total):
                        db.rows[legacy._path(witness)] = Document(date(59), legacy._record(witness, png))

                def guest(ident):
                    calls.append((db.read_transactions, ident))
                    value = guests[ident]
                    if fault == "changed-guest" and db.read_transactions == 2 and ident == f"{UID}_{total}":
                        return value | {"updateTime": date(59)}
                    return value

                def read(tx, *paths, mask=None, require_complete):
                    if (len(paths) == 6 and paths[-2:] == (("communityVectorAccountVisibility", UID),
                                                          ("communityVectorOwnerVisibility", UID))):
                        self.assertEqual(["state", "createdAtMs"], mask)
                        self.assertTrue(require_complete)
                        owner_gate_calls.append(db.read_transactions)
                    if paths and paths[0][0] == legacy.COLLECTION:
                        batches.append(len(paths))
                        wire = {"transaction": tx, "documents": [db.path(p) for p in paths]}
                        self.assertTrue(allows_catalog_operation("POST", ":batchGet", wire))
                    return original_read(tx, *paths, mask=mask, require_complete=require_complete)

                original_read = db.read
                db.read = read
                clock = lambda: 50 if fault == "deadline" and db.read_transactions == 2 else 0
                def run_review():
                    return review_exact_public_library(
                        db, cutoff=CUTOFF, enabled=True, clock=clock, guest_read=guest,
                        read_legacy_asset_batch=legacy.read_legacy_asset_batch, discovery_factory=lambda: db,
                    )

                if fault or total == 7:
                    with self.assertRaises((Unavailable, legacy.Unavailable)):
                        run_review()
                    if total == 7:
                        self.assertEqual(([], []), (batches, calls))
                    continue
                regular, expert, outputs = run_review()
                self.assertEqual([3, total - 3], batches)
                self.assertEqual(len(regular["rows"]), total)
                self.assertEqual([], expert["rows"])
                self.assertEqual(set(originals.values()), {v for k, v in outputs.items() if k.endswith(".png")})
                self.assertEqual({(phase, ident) for phase in (1, 2) for ident in guests}, set(calls))
                self.assertEqual(2 * total, len(calls))
                self.assertEqual([2], owner_gate_calls)
                if total == 4:
                    # A subsequent independent proof must see new owner visibility.
                    db.rows[("communityVectorOwnerVisibility", UID)] = Document(date(59), {"state": "hidden"})
                    next_regular, next_expert, next_outputs = run_review()
                    self.assertEqual([], next_regular["rows"])
                    self.assertEqual([], next_expert["rows"])
                    self.assertEqual({}, next_outputs)
                    self.assertEqual([2, 4], owner_gate_calls)

    def test_legacy_owner_gate_cache_is_bound_to_db_transaction_and_uid(self):
        db = Store()
        other_uid = "OtherSyntheticOwner"
        db.rows[("communityVectorAccountVisibility", other_uid)] = Document(date(59), {"state": "hidden"})
        cache = _LegacyOwnerGateCache(db, TX)
        self.assertTrue(cache.allowed(db, TX, UID))
        self.assertFalse(cache.allowed(db, TX, other_uid))
        self.assertTrue(cache.allowed(db, TX, UID))
        with self.assertRaises(Unavailable):
            cache.allowed(Store(), TX, UID)
        with self.assertRaises(Unavailable):
            cache.allowed(db, "different-transaction", UID)
        with self.assertRaises(Unavailable):
            cache.allowed(db, TX, "../not-an-owner")
        db.rows[("communityVectorAccountVisibility", UID)] = Document(date(59), {"state": "hidden"})
        self.assertFalse(_LegacyOwnerGateCache(db, TX).allowed(db, TX, UID))

    def test_undated_expert_exact_guest_twice_and_never_fake_date(self):
        db, first, _, expected = populated()
        row = db.rows[first]
        fields_without_date = {k: v for k, v in row.fields.items() if k != "publishedAt"}
        db.rows[first] = Document(row.version, fields_without_date)
        seen = []
        def guest(ident):
            seen.append(ident)
            return expected[0]
        _, expert, payloads = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, expert_guest_read=guest,
        )
        entry = expert["rows"][-1]
        self.assertIsNone(entry["row"]["publishedAt"])
        self.assertEqual(expected[0], payloads[entry["row"]["stem"] + ".png"])
        self.assertEqual([first[1], first[1]], seen)
        for answers in ([expected[1]], [expected[0], expected[1]]):
            iterator = iter(answers)
            with self.assertRaises(Unavailable):
                review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                            expert_guest_read=lambda _ident: next(iterator))
        del db.jobs[first[1]]
        _, with_attested_owner, _ = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, expert_guest_read=guest,
        )
        self.assertEqual(expert, with_attested_owner)
        db.jobs[first[1]] = ("invalid-job", {"status": "published", "owner": OWNER, "publicationId": first[1]})
        with self.assertRaises(Unavailable):
            review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                        expert_guest_read=lambda _ident: self.fail("no fallback for invalid job"))
        del db.jobs[first[1]]
        db.rows[first] = Document(row.version, fields_without_date | {"ownerKey": "f" * 64})
        with self.assertRaises(Unavailable):
            review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                        expert_guest_read=lambda _ident: self.fail("no public read before owner proof"))
        db.rows[first] = Document(row.version, fields_without_date | {"publicationVisibility": "hidden"})
        _, expert, _ = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
            expert_guest_read=lambda _ident: self.fail("no public read for hidden rows"),
        )
        self.assertEqual(1, len(expert["rows"]))

    def test_undated_expert_admission_matches_existing_six_row_discovery_bound(self):
        for total in (4, 5, 6, 7):
            with self.subTest(total=total):
                db, _, _, _ = populated()
                expected = {}
                for index in range(total):
                    raw = image(42, 20 + index)
                    key = db.insert_expert(index + 3, date(31 + index), raw)
                    row = db.rows[key]
                    db.rows[key] = Document(row.version, {
                        k: v for k, v in row.fields.items() if k != "publishedAt"
                    })
                    expected[key[1]] = raw
                calls = []

                def guest(ident):
                    calls.append(ident)
                    return expected[ident]

                def review():
                    return review_exact_public_library(
                        db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                        expert_guest_read=guest, discovery_factory=lambda: db,
                    )

                if total == 7:
                    with self.assertRaisesRegex(LibraryCoverageUnavailable, "^library-byte-limit$"):
                        review()
                    self.assertEqual([], calls)
                    continue
                regular, expert, payloads = review()
                undated = [r["row"] for r in expert["rows"] if r["row"]["publishedAt"] is None]
                self.assertEqual(total, len(undated))
                self.assertEqual(total + 2, len(expert["rows"]))
                self.assertEqual(2, len(regular["rows"]))
                self.assertEqual(set(expected.values()), {payloads[r["stem"] + ".png"] for r in undated})
                self.assertCountEqual(calls, list(expected) * 2)

    def test_legacy_regular_anchor_required_to_accept_genuinely_absent_expert_generation(self):
        db, first, _, _ = populated()
        row = db.rows[first]
        undated = {k: v for k, v in row.fields.items() if k != "publishedAt"}
        db.rows[first] = Document(row.version, undated)
        del db.jobs[first[1]]
        db.rows.pop(("communityAccountErasureAccountGenerations", UID))
        source = next(r for r in _scan(db, TX, first[0], lambda: None) if r.name.endswith(first[1]))
        def eligible(regular, experts=None):
            return _current_public_row(db, TX, first[0], source, {},
                                       expert_owners=experts or {}, legacy_regular_owners=regular)
        with self.assertRaises(Unavailable):
            eligible({}, {OWNER: UID})
        self.assertTrue(eligible({OWNER: UID}))
        db.rows[("communityAccountVisibility", OWNER)] = Document(date(59), {"state": "hidden"})
        self.assertFalse(eligible({OWNER: UID}))
        del db.rows[("communityAccountVisibility", OWNER)]
        _, fence = native_erasure_operation_path(UID)
        db.rows[("communityAccountErasureOwnerFences", fence.upper())] = Document(date(59), {})
        self.assertFalse(eligible({OWNER: UID}))
        db.rows[("communityAccountErasureAccountGenerations", UID)] = Document(date(59), {})
        with self.assertRaises(Unavailable):
            eligible({OWNER: UID})

    def test_full_library_rejects_missing_older_canonical_profile(self):
        db, _, _, expected = populated()
        oldest, = (key[1] for key, value in db.rows.items() if key[0] == "regularGalleryCanonicalPng"
                   and value.fields["png"] == expected[-1])
        del db.rows[("regularGalleryCanonicalProfile", oldest)]
        self.assertEqual(3, len(run(db)))
        with self.assertRaisesRegex(LibraryCoverageUnavailable, "^regular-canonical-proof-unavailable$"):
            review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)

        db, _, _, _ = populated()
        key = ("designs", UID + "_2")
        marker = db.rows[key]
        unstamped = dict(marker.fields)
        del unstamped["publishedAt"]
        db.rows[key] = Document(marker.version, unstamped)
        with self.assertRaisesRegex(LibraryCoverageUnavailable, "^vector-missing-published-at$"):
            review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)

    def test_proven_hidden_refills_from_next_exact_eligible_item(self):
        db, first, _, expected = populated()
        row = db.rows[first]
        db.rows[first] = Document(date(59), row.fields | {"publicationVisibility": "hidden"})
        rows = run(db)
        self.assertEqual(expected[1:], tuple(row.png for row in rows))
        self.assertEqual(["vector", "expert", "vector"], [row.kind for row in rows])

    def test_missing_or_wrong_winning_expert_bytes_fail_not_skip(self):
        for corrupt in (None, b"not the saved PNG"):
            db, first, _, _ = populated()
            row = db.rows[first]
            changed = dict(row.fields)
            if corrupt is None:
                changed.pop("payload")
            else:
                changed["payload"] = corrupt
            db.rows[first] = Document(row.version, changed)
            with self.assertRaises(Unavailable):
                run(db)
            self.assertEqual(1, db.read_transactions)

    def test_missing_saved_regular_profile_and_unknown_date_fail_closed(self):
        db, _, _, expected = populated()
        winner, = (key[1] for key, value in db.rows.items() if key[0] == "regularGalleryCanonicalPng"
                   and value.fields["png"] == expected[1])
        del db.rows[("regularGalleryCanonicalProfile", winner)]
        with self.assertRaises(Unavailable):
            run(db)
        db, _, _, _ = populated()
        key = "designs", UID + "_2"
        marker = db.rows[key]
        unstamped = dict(marker.fields)
        unstamped.pop("publishedAt")
        db.rows[key] = Document(marker.version, unstamped)
        with self.assertRaises(Unavailable):
            run(db)


    def test_native_replacement_scope_is_singleton_unmasked_exact_only(self):
        from regular_content_replacement import HEADS, OPERATIONS, WAKE

        head = f"{PREFIX}/{HEADS}/" + "a" * 64
        operation = f"{PREFIX}/{OPERATIONS}/" + "b" * 64
        ordinary = f"{PREFIX}/regularGalleryStableSlots/" + "c" * 64
        for doc in (head, operation):
            with self.subTest(collection=doc.split("/")[-2]):
                valid = {"transaction": TX, "documents": [doc]}
                self.assertTrue(allows_catalog_operation("POST", ":batchGet", valid))
                self.assertFalse(allows_catalog_operation("POST", ":batchGet", valid | {
                    "mask": {"fieldPaths": ["status"]}}))
                self.assertFalse(allows_catalog_operation("GET", ":batchGet", valid))
                self.assertFalse(allows_catalog_operation("POST", ":commit", valid))
                self.assertFalse(allows_catalog_operation("POST", ":batchGet", {"documents": [doc]}))
        for docs in ([head, head], [head, operation], [head, ordinary], [ordinary, operation],
                     [head[:-1]], [head + "/nested"], [head[:-64] + "A" * 64],
                     [f"{PREFIX}/{WAKE}/" + "d" * 64]):
            self.assertFalse(allows_catalog_operation("POST", ":batchGet", {
                "transaction": TX, "documents": docs}))
        for collection in (HEADS, OPERATIONS, WAKE):
            self.assertFalse(allows_catalog_operation("POST", ":runQuery", {
                "transaction": TX, "structuredQuery": {"from": [{"collectionId": collection}], "limit": 1}}))

    def test_real_current_regular_library_observation_obeys_transport_scope(self):
        from regular_content_replacement import HEADS, OPERATIONS
        db, _, _, expected = populated()
        original = db.read
        observed = []
        expected_stable = {row.fields["stableId"] for path, row in db.rows.items()
                           if path[0] == "regularGalleryStableSlots"}

        def read(tx, *paths, mask=None, require_complete):
            wire = {"transaction": tx, "documents": [db.path(path) for path in paths]}
            if mask is not None:
                wire["mask"] = {"fieldPaths": list(mask)}
            self.assertTrue(allows_catalog_operation("POST", ":batchGet", wire), paths)
            if any(path[0] in (HEADS, OPERATIONS) for path in paths):
                self.assertEqual(1, len(paths))
                self.assertIsNone(mask)
                observed.extend(paths)
            return original(tx, *paths, mask=mask, require_complete=require_complete)

        db.read = read
        regular, expert, payloads = review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)
        self.assertTrue(regular["complete"] and expert["complete"])
        self.assertEqual(1, db.read_transactions)
        self.assertEqual({(HEADS, stable) for stable in expected_stable}, set(observed))
        self.assertEqual(len(expected_stable), len(observed))
        self.assertEqual(2, len(regular["rows"]))
        for index, entry in enumerate(regular["rows"]):
            stem = entry["row"]["stem"]
            self.assertEqual(expected[index * 2 + 1], payloads[stem + ".png"])


    def test_current_regular_catalog_reuses_exact_binding_without_dropping_final_fences(self):
        db, _, _, expected = populated()
        original = db.read
        bindings = {path for path in db.rows if path[0] == "regularGalleryStableSlots"}
        single, final, reverse, masked_native = [], [], [], []
        # Every authority input still precedes the reverse/receipt/assets in the
        # same authoritative transaction, even across bounded physical chunks.
        parent, erase = native_erasure_operation_path(UID)
        common = {("communityAccountErasureAccountGenerations", UID), ("config", "community"),
                  (parent, erase), (parent, erase.upper()),
                  ("communityAccountErasureOwnerFences", erase),
                  ("communityAccountErasureOwnerFences", erase.upper()),
                  ("communityVectorAccountVisibility", UID), ("communityVectorOwnerVisibility", UID),
                  ("communityAccountVisibility", OWNER)}
        authority, receipts, assets, expected_probes = {}, {}, {}, {}
        for binding in bindings:
            row = db.rows[binding].fields
            design = row["designId"]
            head = ("regularGalleryHeads", design)
            required = common | {head, ("designs", design), binding}
            expected_probes[head] = binding
            rev = ("regularGalleryStableReverse", row["stableId"])
            receipt = ("regularGalleryOperations", db.rows[head].fields["operationId"])
            authority[rev] = required
            receipts[receipt] = rev
            operation = row["operationId"]
            for collection in ("regularGalleryFinalOperations", "regularGalleryCanonicalPng", "regularGalleryCanonicalProfile"):
                assets[(collection, operation)] = receipt
        observed, link_probes = set(), []

        def read(tx, *paths, mask=None, require_complete):
            wire = {"transaction": tx, "documents": [db.path(path) for path in paths]}
            if mask is not None:
                wire["mask"] = {"fieldPaths": list(mask)}
            self.assertTrue(allows_catalog_operation("POST", ":batchGet", wire), paths)
            if len(paths) == 1 and paths[0] in bindings:
                single.extend(paths)
            if mask == list(COLLECTIONS["designs"][1]) and all(path[0] == "designs" for path in paths):
                masked_native.extend(paths)
            self.assertEqual(TX, tx)
            self.assertIs(True, require_complete)
            self.assertLessEqual(len(paths), 16)
            self.assertEqual(len(set(paths)), len(paths))
            if db.read_transactions == 2 and mask is None:
                # The exact unmasked classification head/binding is the only seeded
                # evidence in the authoritative transaction; all remaining authority
                # still precedes the reverse, receipt and assets.
                if all(path[0] in ("regularGalleryHeads", "regularGalleryStableSlots") for path in paths):
                    self.assertFalse(final or reverse or set(receipts) & observed)
                    self.assertEqual(0, len(paths) % 2)
                    for head, binding in zip(paths[::2], paths[1::2], strict=True):
                        self.assertEqual(expected_probes[head], binding)
                        link_probes.append((head, binding))
                        final.append(binding)
                    observed.update(paths)
                    return original(tx, *paths, mask=mask, require_complete=require_complete)
                self.assertFalse(set(paths) & (set(expected_probes) | bindings))
                for path in paths:
                    if path in authority:
                        self.assertTrue(authority[path] <= observed, authority[path] - observed)
                        self.assertIn(("regularGalleryStableSlots", db.rows[path].fields["bindingKey"]), final)
                        reverse.append(path)
                    if path in receipts:
                        self.assertIn(receipts[path], observed)
                    if path in assets:
                        self.assertIn(assets[path], observed)
                rows = original(tx, *paths, mask=mask, require_complete=require_complete)
                observed.update(paths)
                return rows
            return original(tx, *paths, mask=mask, require_complete=require_complete)

        db.read = read
        regular, expert, payloads = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, discovery_factory=lambda: db,
            read_legacy_asset_batch=legacy.read_legacy_asset_batch,
        )
        self.assertTrue(regular["complete"] and expert["complete"])
        self.assertEqual(2, db.read_transactions)
        self.assertEqual([], single)  # native catalog reuses exact classification binding
        self.assertEqual([], masked_native)  # the full source projection is the exact native read
        self.assertCountEqual(link_probes, expected_probes.items())
        self.assertCountEqual(final, bindings)
        self.assertCountEqual(reverse, authority)
        self.assertTrue(set(assets) <= observed)
        self.assertTrue(set(receipts) <= observed)
        self.assertEqual({expected[1], expected[3]}, {payloads[entry["row"]["stem"] + ".png"]
                         for entry in regular["rows"]})

    def test_deferred_native_projection_rejects_same_version_field_mismatch_before_receipt(self):
        for defect in ("changed", "missing"):
            with self.subTest(defect=defect):
                db, _, _, _ = populated()
                key = ("designs", UID + "_1")
                source = db.rows[key]
                db.rows[key] = Document(source.version, source.fields | {"title": "Pointer 1"})
                scan = _scan(db, TX, "designs", lambda: None)
                expected = next(row for row in scan if row.name == db.path(key))
                calls = []
                original = db.read

                def read(tx, *paths, mask=None, require_complete):
                    self.assertEqual(TX, tx)
                    self.assertTrue(require_complete)
                    calls.append(paths)
                    result = original(tx, *paths, mask=mask, require_complete=require_complete)
                    if key in paths and mask is None:
                        current = result[paths.index(key)]
                        modified = dict(current.fields)
                        if defect == "changed":
                            modified["title"] = "Pointer 9"
                        else:
                            del modified["title"]
                        result[paths.index(key)] = Document(current.version, modified)
                    return result

                db.read = read
                from firebase_gallery_vector import Unavailable as InvalidAsset
                with self.assertRaises(InvalidAsset):
                    read_current_regular_catalog_assets(
                        db, TX, key[1], source_version=expected.version,
                        published_at=expected.published_at, catalog_fields=expected.fields,
                    )
                self.assertEqual(1, len(calls))
                self.assertIn(key, calls[0])
                with self.assertRaises(Unavailable):
                    review_exact_public_library(
                        db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, discovery_factory=lambda: db,
                        read_legacy_asset_batch=legacy.read_legacy_asset_batch,
                    )

    def test_deferred_native_excluded_row_still_requires_exact_masked_read(self):
        db, _, _, _ = populated()
        source = _scan(db, TX, "designs", lambda: None)[0]
        key = ("designs", source.name.rsplit("/", 1)[-1])
        masked = []
        original = db.read

        def read(tx, *paths, mask=None, require_complete):
            self.assertEqual(TX, tx)
            self.assertTrue(require_complete)
            self.assertEqual(list(COLLECTIONS["designs"][1]), mask)
            masked.extend(paths)
            return original(tx, *paths, mask=mask, require_complete=require_complete)

        db.read = read
        owners = {(UID, None, False): (GEN, False)}
        self.assertFalse(_current_public_row(
            db, TX, "designs", source, owners, defer_native_catalog_exact=True,
        ))
        self.assertEqual([key], masked)

    def test_bad_catalog_reverse_is_rejected_before_original_receipt_or_asset_reads(self):
        db, _, _, _ = populated()
        binding_path = next(path for path in db.rows if path[0] == "regularGalleryStableSlots")
        binding = db.rows[binding_path]
        reverse_path = ("regularGalleryStableReverse", binding.fields["stableId"])
        reverse = db.rows[reverse_path]
        db.rows[reverse_path] = Document(reverse.version, reverse.fields | {"bindingKey": "f" * 64})
        design = binding.fields["designId"]
        source = db.rows[("designs", design)]
        read = db.read
        calls = []

        def observed(tx, *paths, mask=None, require_complete):
            self.assertEqual(TX, tx)
            self.assertTrue(require_complete)
            self.assertIsNone(mask)
            self.assertTrue(allows_catalog_operation("POST", ":batchGet", {
                "transaction": tx, "documents": [db.path(path) for path in paths],
            }))
            calls.append(paths)
            return read(tx, *paths, mask=mask, require_complete=require_complete)

        db.read = observed
        from firebase_gallery_vector import Unavailable as InvalidAsset
        with self.assertRaises(InvalidAsset):
            read_current_regular_catalog_assets(
                db, TX, design, source_version=source.version, published_at=source.fields["publishedAt"].value,
            )
        self.assertEqual(2, len(calls))
        self.assertIn(binding_path, calls[0])
        self.assertEqual((reverse_path,), calls[1])

    def test_current_regular_direct_catalog_rejects_bad_reverse_and_final_binding(self):
        for defect in ("wrong-reverse-key", "wrong-reverse-version", "changed-classification-binding"):
            db, _, _, _ = populated()
            binding_path = next(path for path in db.rows if path[0] == "regularGalleryStableSlots")
            binding = db.rows[binding_path]
            reverse_path = ("regularGalleryStableReverse", binding.fields["stableId"])
            reverse = db.rows[reverse_path]
            if defect == "wrong-reverse-key":
                db.rows[reverse_path] = Document(reverse.version, reverse.fields | {"bindingKey": "f" * 64})
            elif defect == "wrong-reverse-version":
                db.rows[reverse_path] = Document(date(57), reverse.fields)
            else:
                original = db.read
                def read(tx, *paths, mask=None, require_complete):
                    rows = original(tx, *paths, mask=mask, require_complete=require_complete)
                    if (db.read_transactions == 2 and mask is None and binding_path in paths
                            and all(path[0] in ("regularGalleryHeads", "regularGalleryStableSlots") for path in paths)):
                        rows[paths.index(binding_path)] = Document(date(57), binding.fields)
                    return rows
                db.read = read
            with self.subTest(defect=defect), self.assertRaises(Unavailable):
                review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                            discovery_factory=lambda: db,
                                            read_legacy_asset_batch=legacy.read_legacy_asset_batch)


    def test_three_native_regular_media_groups_match_direct_snapshot(self):
        db, _, _, _ = populated()
        db.insert_regular(3, date(25), image(100, 6))
        before = deepcopy(db.rows)
        expected = review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)
        db.read_transactions = 0
        original = db.read
        parent, erase = native_erasure_operation_path(UID)
        authority = {("communityAccountErasureAccountGenerations", UID), ("config", "community"),
                     (parent, erase), (parent, erase.upper()),
                     ("communityAccountErasureOwnerFences", erase),
                     ("communityAccountErasureOwnerFences", erase.upper()),
                     ("communityVectorAccountVisibility", UID), ("communityVectorOwnerVisibility", UID),
                     ("communityAccountVisibility", OWNER)} | {("designs", UID + "_" + str(slot)) for slot in (1, 2, 3)}
        exact_links = {path for path in db.rows if path[0] in ("regularGalleryHeads", "regularGalleryStableSlots")}
        authority_requests, link_requests = [], []
        samples = {"regularGalleryCanonicalPng": [], "regularGalleryCanonicalProfile": []}

        def read(tx, *paths, mask=None, require_complete):
            self.assertEqual(TX, tx)
            self.assertTrue(require_complete)
            wire = {"transaction": tx, "documents": [db.path(path) for path in paths]}
            if mask is not None:
                wire["mask"] = {"fieldPaths": list(mask)}
            self.assertTrue(allows_catalog_operation("POST", ":batchGet", wire), paths)
            if db.read_transactions == 2 and mask is None:
                if set(paths) <= authority:
                    authority_requests.append(paths)
                if set(paths) & exact_links:
                    self.assertTrue(set(paths) <= exact_links)
                    link_requests.append(paths)
            for collection in samples:
                if any(path[0] == collection for path in paths):
                    self.assertTrue(all(path[0] == collection for path in paths))
                    self.assertIsNone(mask)
                    samples[collection].append(len(paths))
            if any(path[0] in ("regularGalleryReplacementHeads", "regularGalleryReplacementOperations")
                   for path in paths):
                self.assertEqual(1, len(paths))
                self.assertIsNone(mask)
            return original(tx, *paths, mask=mask, require_complete=require_complete)

        db.read = read
        actual = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
            discovery_factory=lambda: db, read_legacy_asset_batch=legacy.read_legacy_asset_batch,
        )
        self.assertEqual(expected, actual)
        self.assertEqual(3, len(actual[0]["rows"]))
        self.assertEqual([8, 4], [len(paths) for paths in authority_requests])
        self.assertCountEqual([p for paths in authority_requests for p in paths], authority)
        self.assertEqual([6], [len(paths) for paths in link_requests])
        self.assertCountEqual(link_requests[0], exact_links)
        self.assertEqual([2, 1], samples["regularGalleryCanonicalPng"])
        self.assertEqual([3], samples["regularGalleryCanonicalProfile"])
        self.assertEqual(before, db.rows)

    def test_native_maximum_media_batch_response_and_fail_closed(self):
        from regular_native_read_batch import _NativeReadBatch, _NeedNativeReads, _RESPONSE_BYTES, _media_row_budget
        from expert_media_ingest import MAX_BYTES as MAX_PNG
        from regular_firestore_contract import MAX_REGULAR_PROFILE_BYTES as MAX_PROFILE
        from firestore_server import FirestoreError
        from unittest.mock import patch
        from time import monotonic

        pngs = [("regularGalleryCanonicalPng", f"{i:064x}") for i in range(1, 4)]
        profiles = [("regularGalleryCanonicalProfile", f"{i:064x}") for i in range(1, 4)]
        replacements = [("regularGalleryReplacementHeads", "a" * 64),
                        ("regularGalleryReplacementOperations", "b" * 64)]
        values = {path: {"schema": 1, "operationId": "a" * 64,
                         "publicationKey": "b" * 64, "incarnation": "c" * 64,
                         "mime": "image/png", "png": b"p" * MAX_PNG,
                         "pngSha256": "d" * 64, "pixelSha256": "e" * 64}
                  for path in pngs}
        values.update({path: {"schema": 1, "operationId": "a" * 64,
                             "mime": "application/json", "profile": b"r" * MAX_PROFILE,
                             "profileSha256": "b" * 64} for path in profiles})
        self.assertLess(2 * _media_row_budget(MAX_PNG), _RESPONSE_BYTES)
        self.assertGreater(3 * _media_row_budget(MAX_PNG), _RESPONSE_BYTES)
        self.assertLess(8 * _media_row_budget(MAX_PROFILE), _RESPONSE_BYTES)
        for defect in (None, "payload-over", "wire-over", "incomplete"):
            with self.subTest(defect=defect):
                db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture-only",
                               read_deadline=monotonic() + 30, catalog_snapshot=True)
                observed = []

                def reply(request, timeout):
                    wire = json.loads(request.data)
                    self.assertTrue(allows_catalog_operation("POST", ":batchGet", wire))
                    self.assertEqual(TX, wire["transaction"])
                    self.assertLessEqual(len(request.data), 16384)
                    paths = [tuple(name.removeprefix(db.prefix + "/").split("/"))
                             for name in wire["documents"]]
                    observed.append(paths)
                    rows = []
                    for name, path in zip(wire["documents"], paths, strict=True):
                        data = values.get(path)
                        if data is None:
                            rows.append({"missing": name, "readTime": CUTOFF})
                            continue
                        if defect == "payload-over" and path == pngs[0]:
                            data = data | {"png": b"p" * (MAX_PNG + 1)}
                        if defect == "wire-over" and path == pngs[0]:
                            data = data | {"png": b"p" * _RESPONSE_BYTES}
                        rows.append({"readTime": CUTOFF, "found": {"name": name,
                                     "updateTime": CREATED, "createTime": CREATED,
                                     "fields": fields(data)}})
                    if defect == "incomplete":
                        rows.pop()
                    payload = json.dumps(rows, ensure_ascii=True).encode()
                    if defect == "wire-over":
                        self.assertGreater(len(payload), _RESPONSE_BYTES)
                    else:
                        self.assertLessEqual(len(payload), _RESPONSE_BYTES)
                    return BytesIO(payload)

                paths = pngs + profiles + replacements
                batch = _NativeReadBatch(db, TX, lambda: None)
                with self.assertRaises(_NeedNativeReads):
                    batch.read(TX, *paths, require_complete=True)
                with patch("firestore_server.urlopen", side_effect=reply):
                    if defect is None:
                        batch.flush()
                        self.assertEqual([pngs[:2], pngs[2:], profiles, [replacements[0]], [replacements[1]]], observed)
                        self.assertEqual([values.get(path) for path in paths],
                                         [row.fields if row else None for row in batch.read(
                                             TX, *paths, require_complete=True)])
                    else:
                        with self.assertRaises((Unavailable, FirestoreError, ValueError)):
                            batch.flush()
                        self.assertEqual([pngs[:2]], observed)
                        self.assertEqual({}, batch.cache)


    def test_catalog_link_seed_requires_exact_transaction_and_defensive_rows(self):
        from regular_native_read_batch import _CatalogLinkSeed, _NativeReadBatch
        db, _, _, _ = populated()
        binding_path = next(path for path in db.rows if path[0] == "regularGalleryStableSlots")
        binding = db.rows[binding_path]
        ident = binding.fields["designId"]
        head_path = ("regularGalleryHeads", ident)
        head = deepcopy(db.rows[head_path])
        seed = _CatalogLinkSeed(db, TX)
        seed.remember(db, TX, ident, (head, binding))
        head.fields["schema"] = 99
        observed = seed.for_window(db, TX, (ident,))
        self.assertEqual(db.rows[head_path], observed[head_path])
        self.assertEqual(binding, observed[binding_path])
        observed[head_path].fields["schema"] = 88
        initial = seed.for_window(db, TX, (ident,))
        batch = _NativeReadBatch(db, TX, lambda: None, initial_reads=initial)
        self.assertEqual([db.rows[head_path], binding], batch.read(TX, head_path, binding_path, require_complete=True))
        self.assertGreater(batch.cache_bytes, 0)
        self.assertEqual({}, batch.pending)
        for call in (
            lambda: seed.for_window(Store(), TX, (ident,)),
            lambda: seed.for_window(db, "different-tx", (ident,)),
            lambda: seed.for_window(db, TX, (ident, ident)),
            lambda: seed.for_window(db, TX, (UID + "_9",)),
            lambda: seed.remember(db, TX, ident, (head, binding)),
            lambda: seed.remember(db, TX, "../bad", (head, binding)),
            lambda: seed.remember(db, TX, UID + "_9", (None, binding)),
            lambda: seed.remember(db, TX, UID + "_9", [head, binding]),
            lambda: _NativeReadBatch(db, TX, lambda: None, initial_reads={("config", "community"): binding}),
            lambda: batch.read("another-tx", head_path, require_complete=True),
            lambda: batch.read(TX, head_path, mask=["schema"], require_complete=True),
        ):
            with self.assertRaises(Unavailable):
                call()
        absent = _CatalogLinkSeed(db, TX)
        absent.remember(db, TX, ident, (db.rows[head_path], None))
        batch = _NativeReadBatch(db, TX, lambda: None, initial_reads=absent.for_window(db, TX, (ident,)))
        self.assertIsNone(batch.read(TX, binding_path, require_complete=True)[0])

    def test_seeded_native_missing_or_invalid_binding_fails_before_related_reverse(self):
        for defect in ("absent", "malformed"):
            with self.subTest(defect=defect):
                db, _, _, _ = populated()
                binding_path = next(path for path in db.rows if path[0] == "regularGalleryStableSlots")
                binding = db.rows[binding_path]
                reverse_path = ("regularGalleryStableReverse", binding.fields["stableId"])
                if defect == "absent":
                    del db.rows[binding_path]
                else:
                    db.rows[binding_path] = Document(binding.version, binding.fields | {"schema": 99})
                original = db.read
                requests = []
                def read(tx, *paths, mask=None, require_complete):
                    requests.extend(paths)
                    return original(tx, *paths, mask=mask, require_complete=require_complete)
                db.read = read
                with self.assertRaises(Unavailable):
                    review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                                discovery_factory=lambda: db,
                                                read_legacy_asset_batch=legacy.read_legacy_asset_batch)
                self.assertNotIn(reverse_path, requests)


    def test_live_catalog_two_lane_snapshot_matches_serial_exact_requests_and_guest_brackets(self):
        from collections import Counter
        from contextlib import nullcontext
        from threading import Barrier, Lock
        from time import monotonic
        from unittest.mock import patch
        from firestore_server import gallery_deadline_scope, gallery_read_deadline, _catalog_pin
        from firebase_library_source_snapshot import _catalog_wave_width

        store, _, second, _ = populated()
        source = store.rows[second]
        store.rows[second] = Document(source.version, {
            key: value for key, value in source.fields.items() if key != "publishedAt"})
        previous = deepcopy(store.rows)

        def exercise(parallel, pinned=False):
            lock = Lock()
            state = {"tx": None, "begins": 0, "inflight": 0, "peak": 0,
                     "refresh": 0, "token_calls": 0, "pin": None}
            requests, barriers, guest_calls = [], {}, []
            end = monotonic() + 30
            ambient = end + 5 if parallel else None

            def token():
                # Synthetic cold then warm equivalent of the lock-protected ADC supplier.
                with lock:
                    if not state["refresh"]:
                        state["refresh"] += 1
                    state["token_calls"] += 1
                    return "synthetic-fixture-token"

            def factory():
                return Firestore("pointify-community-preview", oauth_token=token,
                                 read_deadline=end, catalog_snapshot=True, catalog_read_time=pinned)

            def urlopen(request, *, timeout):
                body = json.loads(request.data)
                suffix = request.full_url.rsplit("/documents", 1)[-1]
                self.assertEqual(ambient, gallery_read_deadline())
                self.assertGreater(timeout, 0)
                self.assertLessEqual(timeout, 4)
                if pinned:
                    self.assertNotIn("transaction", body)
                    with lock:
                        if "readTime" not in body:
                            self.assertEqual(":batchGet", suffix)
                            self.assertEqual({"documents": [PREFIX + "/config/community"],
                                              "mask": {"fieldPaths": ["enabled", "publicReadEnabled"]}}, body)
                            self.assertEqual(0, state["inflight"])
                            state["begins"] += 1
                            phase = "fixture-tx-" + str(state["begins"])
                            self.assertLessEqual(state["begins"], 2)
                            state["pin"] = f"2026-01-03T00:00:00.00000{state['begins']}Z"
                            barriers[phase] = Barrier(2, timeout=5)
                            requests.append((":anchor", json.dumps(body, sort_keys=True)))
                            source = store.read(TX, ("config", "community"), mask=["enabled", "publicReadEnabled"],
                                                require_complete=True)[0]
                            return BytesIO(json.dumps([{"readTime": state["pin"], "found": {
                                "name": PREFIX + "/config/community", "fields": fields(source.fields),
                                "updateTime": source.version}}]).encode())
                        self.assertEqual(state["pin"], body["readTime"])
                        self.assertEqual(state["pin"], _catalog_pin.get()[2])
                        body = {key: value for key, value in body.items() if key != "readTime"}
                        body["transaction"] = "fixture-tx-" + str(state["begins"])
                self.assertTrue(allows_catalog_operation("POST", suffix, body), suffix)
                with lock:
                    requests.append((suffix, json.dumps(body, sort_keys=True)))
                    if suffix == ":beginTransaction":
                        self.assertEqual({"options": {"readOnly": {}}}, body)
                        self.assertIsNone(state["tx"])
                        state["begins"] += 1
                        state["tx"] = "fixture-tx-" + str(state["begins"])
                        barriers[state["tx"]] = Barrier(2, timeout=5)
                        return BytesIO(json.dumps({"transaction": state["tx"]}).encode())
                    if not pinned:
                        self.assertEqual(state["tx"], body["transaction"])
                    if suffix == ":rollback":
                        self.assertEqual(0, state["inflight"])
                        state["tx"] = None
                        return BytesIO(b"{}")
                    state["inflight"] += 1
                    state["peak"] = max(state["peak"], state["inflight"])
                try:
                    if suffix == ":runQuery":
                        query = body["structuredQuery"]
                        collection = query["from"][0]["collectionId"]
                        if parallel and collection in COLLECTIONS and "startAt" not in query:
                            barriers[body["transaction"]].wait()
                        result = store.request("POST", suffix, body | {"transaction": TX})
                    elif suffix == ":batchGet":
                        paths = [tuple(name.removeprefix(PREFIX + "/").split("/"))
                                 for name in body["documents"]]
                        found = store.read(TX, *paths, mask=body.get("mask", {}).get("fieldPaths"),
                                           require_complete=True)
                        result = [{"readTime": CUTOFF, "missing": name} if row is None else {
                            "readTime": CUTOFF, "found": {"name": name, "updateTime": row.version,
                                                             "createTime": CREATED, "fields": fields(row.fields)}}
                                  for name, row in zip(body["documents"], found, strict=True)]
                    else:
                        self.fail("unexpected request or write")
                    if pinned:
                        result = [row | {"readTime": state["pin"]} for row in result]
                    return BytesIO(json.dumps(result).encode())
                finally:
                    with lock:
                        state["inflight"] -= 1

            def guest(ident):
                with lock:
                    self.assertIsNone(state["tx"])
                    self.assertIsNone(_catalog_pin.get())
                    self.assertEqual(0, state["inflight"])
                    self.assertEqual(second[1], ident)
                    guest_calls.append(state["begins"])
                return source.fields["payload"]

            db = factory()
            with (gallery_deadline_scope(ambient) if parallel else nullcontext()), \
                    patch("firestore_server.urlopen", side_effect=urlopen):
                self.assertEqual(2 if parallel else 1, _catalog_wave_width(db))
                result = review_exact_public_library(
                    db, cutoff=CUTOFF, enabled=True, discovery_factory=factory,
                    expert_guest_read=guest, read_legacy_asset_batch=legacy.read_legacy_asset_batch,
                )
            self.assertEqual([1, 2], guest_calls)
            self.assertEqual(2 if parallel else 1, state["peak"])
            self.assertEqual(2, state["begins"])
            self.assertEqual(1, state["refresh"])
            self.assertEqual(len(requests), state["token_calls"])
            self.assertIsNone(state["tx"])
            self.assertEqual(0, state["inflight"])
            return result, Counter(requests)

        serial, serial_requests = exercise(False)
        paired, paired_requests = exercise(True)
        self.assertEqual(serial, paired)
        self.assertEqual(serial_requests, paired_requests)
        pinned, pinned_requests = exercise(True, pinned=True)
        self.assertEqual(serial, pinned)
        self.assertEqual(2, sum(count for (suffix, _), count in pinned_requests.items() if suffix == ":anchor"))
        self.assertEqual(sum(paired_requests.values()) - 2, sum(pinned_requests.values()))
        self.assertEqual(Counter({key: count for key, count in paired_requests.items()
                                  if key[0] not in (":beginTransaction", ":rollback")}),
                         Counter({key: count for key, count in pinned_requests.items() if key[0] != ":anchor"}))
        self.assertEqual(previous, store.rows)

    def test_server_readtime_anchor_and_response_fail_closed_without_replay(self):
        from time import monotonic
        from unittest.mock import patch
        from firestore_server import FirestoreError, gallery_deadline_scope, _catalog_pin
        from firebase_library_source_snapshot import _query

        name = PREFIX + "/config/community"
        anchor_doc = {"name": name, "fields": fields({"enabled": True, "publicReadEnabled": True}),
                      "updateTime": CREATED}
        # A server response with nine fractional digits is admitted only if
        # exactly representable at microsecond precision; no rounding.
        stamp, pin = "2026-01-03T00:00:00.123456000Z", "2026-01-03T00:00:00.123456Z"
        good = [{"found": anchor_doc, "readTime": stamp}]
        wrong_stamps = (None, "", "not-time", "2026-01-03T00:00:00.123456001Z",
                        "2026-02-30T00:00:00Z", "2026-01-03T00:00:00+00:00")
        invalid_anchors = [[], [{"missing": name, "readTime": stamp}], good + good,
                           [{"found": anchor_doc | {"name": PREFIX + "/config/communityGallery"}, "readTime": stamp}],
                           [{"found": anchor_doc | {"fields": fields({"writesEnabled": True})}, "readTime": stamp}]]
        invalid_anchors += [[{"found": anchor_doc, "readTime": value}] for value in wrong_stamps]
        end = monotonic() + 30
        db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture", read_deadline=end,
                       catalog_snapshot=True, catalog_read_time=True)

        for invalid in invalid_anchors:
            with self.subTest(anchor=invalid):
                requests = []
                def rejected(request, *, timeout):
                    requests.append(json.loads(request.data))
                    return BytesIO(json.dumps(invalid).encode())
                with gallery_deadline_scope(end+5), patch("firestore_server.urlopen", side_effect=rejected):
                    with self.assertRaises(FirestoreError):
                        db.transact(lambda _: self.fail("invalid anchor called reader"), read_only=True)
                self.assertEqual([{"documents": [name], "mask": {"fieldPaths": ["enabled", "publicReadEnabled"]}}], requests)
                self.assertIsNone(_catalog_pin.get())

        target = PREFIX + "/config/communityGallery"
        invalid_replies = ([], [{}], [{"missing": target, "readTime": "2026-01-03T00:00:00.123457Z"}],
                           [{"missing": target, "readTime": None}],
                           [{"readTime": pin}, {"readTime": "2026-01-03T00:00:00.123455Z", "done": True}])
        for query in (False, True):
            for invalid in invalid_replies:
                calls = []
                def reply(request, *, timeout):
                    wire = json.loads(request.data)
                    calls.append(wire)
                    if len(calls) == 1:
                        self.assertNotIn("readTime", wire)
                        return BytesIO(json.dumps(good).encode())
                    self.assertNotIn("transaction", wire)
                    self.assertEqual(pin, wire["readTime"])
                    return BytesIO(json.dumps(invalid).encode())
                def callback(local):
                    if query:
                        return db.request("POST", ":runQuery", {"transaction": local, "structuredQuery": _query("designs")}), []
                    return db.read(local, ("config", "communityGallery"), require_complete=True), []
                with (self.subTest(query=query, invalid=invalid), gallery_deadline_scope(end+5),
                      patch("firestore_server.urlopen", side_effect=reply)):
                    with self.assertRaises(FirestoreError):
                        db.transact(callback, read_only=True)
                self.assertEqual(2, len(calls))
                self.assertIsNone(_catalog_pin.get())

    def test_server_readtime_scope_cannot_escape_or_retry_and_default_write_unchanged(self):
        from time import monotonic
        from unittest.mock import patch
        from firestore_server import FirestoreError, gallery_deadline_scope, _catalog_pin
        end = monotonic() + 30
        db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture", read_deadline=end,
                       catalog_snapshot=True, catalog_read_time=True)
        other = Firestore("pointify-community-preview", oauth_token=lambda: "fixture", read_deadline=end,
                          catalog_snapshot=True, catalog_read_time=True)
        pin = "2026-01-03T00:00:00.000000Z"
        anchor_name = PREFIX + "/config/community"
        target = PREFIX + "/config/communityGallery"
        anchor = [{"readTime": pin, "found": {"name": anchor_name, "updateTime": CREATED,
                  "fields": fields({"enabled": True, "publicReadEnabled": True})}}]
        calls, locals_seen = [], []
        def reply(request, *, timeout):
            body = json.loads(request.data)
            calls.append(body)
            self.assertNotIn("transaction", body)
            if len(calls) == 1:
                self.assertEqual([anchor_name], body["documents"])
                self.assertNotIn("readTime", body)
                return BytesIO(json.dumps(anchor).encode())
            self.assertEqual({"documents": [target], "readTime": pin}, body)
            return BytesIO(json.dumps([{"missing": target, "readTime": "2026-01-03T00:00:00Z"}]).encode())
        def proof(local):
            locals_seen.append(local)
            self.assertEqual([None], db.read(local, ("config", "communityGallery"), require_complete=True))
            for invalid in (dict(transaction=local, documents=[target], readTime=pin),
                            dict(transaction="wrong-local", documents=[target]),
                            dict(transaction=local, documents=[PREFIX + "/unapproved/row"])):
                with self.assertRaises(FirestoreError):
                    db.request("POST", ":batchGet", invalid)
            with self.assertRaises(FirestoreError):
                other.read(local, ("config", "communityGallery"), require_complete=True)
            with self.assertRaises(FirestoreError):
                db.transact(lambda _: (None, []), read_only=True)
            raise FirestoreError("ABORTED")
        with gallery_deadline_scope(end+5), patch("firestore_server.urlopen", side_effect=reply):
            with self.assertRaises(FirestoreError):
                db.transact(lambda _: self.fail("write mode entered"), read_only=False)
            self.assertEqual([], calls)
            with self.assertRaises(FirestoreError) as error:
                db.transact(proof, read_only=True)
            self.assertEqual("ABORTED", error.exception.code)
            self.assertIsNone(_catalog_pin.get())
            with self.assertRaises(FirestoreError):
                db.read(locals_seen[0], ("config", "communityGallery"), require_complete=True)
        self.assertEqual(2, len(calls))

        # Same transport, ordinary write transaction remains exactly as before.
        plain = Firestore("pointify-community-preview", oauth_token=lambda: "fixture")
        original = []
        def execute(method, suffix, body):
            original.append((method, suffix, body))
            return {"transaction": TX} if suffix == ":beginTransaction" else {}
        with patch.object(plain, "request", side_effect=execute):
            self.assertEqual("written", plain.transact(lambda tx: ("written", [{"witness": tx}])))
        self.assertEqual([("POST", ":beginTransaction", {"options": {"readWrite": {}}}),
                          ("POST", ":commit", {"transaction": TX, "writes": [{"witness": TX}]})], original)

    def test_server_readtime_bad_peer_drains_and_deadline_never_replays(self):
        from threading import Barrier, Event, Lock
        from time import monotonic
        from unittest.mock import patch
        from firestore_server import FirestoreError, gallery_deadline_scope, _catalog_pin
        from firebase_library_source_snapshot import _catalog_read_wave
        end = monotonic() + 30
        pin = "2026-01-03T00:00:00.000001Z"
        anchor_name = PREFIX + "/config/community"
        db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture", read_deadline=end,
                       catalog_snapshot=True, catalog_read_time=True)
        anchor = [{"readTime": pin, "found": {"name": anchor_name, "updateTime": CREATED,
                  "fields": fields({"enabled": True, "publicReadEnabled": True})}}]
        calls, lock, pair = [], Lock(), Barrier(2, timeout=5)
        failed, drained = Event(), Event()
        one = ("regularGalleryHeads", UID + "_1")
        two = ("regularGalleryHeads", UID + "_2")
        def reply(request, *, timeout):
            body = json.loads(request.data)
            with lock:
                calls.append(body)
            if "readTime" not in body:
                return BytesIO(json.dumps(anchor).encode())
            self.assertEqual(pin, body["readTime"])
            self.assertEqual(pin, _catalog_pin.get()[2])
            pair.wait()
            target = body["documents"][0]
            if target == db.path(one):
                failed.set()
                return BytesIO(json.dumps([{"missing": target, "readTime": CREATED}]).encode())
            self.assertEqual(db.path(two), target)
            self.assertTrue(failed.wait(5))
            drained.set()
            return BytesIO(json.dumps([{"missing": target, "readTime": pin}]).encode())
        def proof(local):
            jobs = tuple(lambda database, scope, guard, path=path:
                         database.read(scope, path, require_complete=True) for path in (one, two))
            return _catalog_read_wave(db, local, lambda: None, jobs), []
        with gallery_deadline_scope(end+5), patch("firestore_server.urlopen", side_effect=reply):
            with self.assertRaises(FirestoreError):
                db.transact(proof, read_only=True)
        self.assertEqual(3, len(calls))
        self.assertTrue(drained.is_set())
        self.assertIsNone(_catalog_pin.get())

        calls.clear()
        clock = [end-10]
        def clock_reply(request, *, timeout):
            calls.append(json.loads(request.data))
            return BytesIO(json.dumps(anchor).encode())
        def expire(local):
            clock[0] = end+1
            return "must-not-escape", []
        with (gallery_deadline_scope(end+5), patch("firestore_server.monotonic", side_effect=lambda: clock[0]),
              patch("firestore_server.urlopen", side_effect=clock_reply)):
            with self.assertRaises(FirestoreError) as expired:
                db.transact(expire, read_only=True)
            self.assertEqual("DEADLINE_EXCEEDED", expired.exception.code)
        self.assertEqual(1, len(calls))
        self.assertIsNone(_catalog_pin.get())

    def test_catalog_wave_drains_both_before_rollback_and_never_retries_aborted(self):
        from threading import Barrier, Event
        from time import monotonic
        from unittest.mock import patch
        from firebase_library_source_snapshot import _catalog_read_wave
        from firestore_server import FirestoreError, gallery_deadline_scope, gallery_read_deadline

        for failed_index in (0, 1):
            with self.subTest(failed_index=failed_index):
                deadline = monotonic() + 20
                db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture",
                               read_deadline=deadline, catalog_snapshot=True)
                pair = Barrier(2, timeout=5)
                peer_done, failed = Event(), Event()
                calls, noted = [], []

                def request(method, suffix, body):
                    calls.append(suffix)
                    if suffix == ":beginTransaction":
                        self.assertEqual({"options": {"readOnly": {}}}, body)
                        return {"transaction": TX}
                    self.assertEqual(":rollback", suffix)
                    self.assertEqual({"transaction": TX}, body)
                    self.assertTrue(peer_done.is_set())
                    return {}

                def worker(index, database, tx, guard):
                    self.assertIs(db, database)
                    self.assertEqual(TX, tx)
                    self.assertEqual(deadline+5, gallery_read_deadline())
                    guard()
                    pair.wait()
                    if index == failed_index:
                        failed.set()
                        raise FirestoreError("ABORTED")
                    self.assertTrue(failed.wait(5))
                    peer_done.set()
                    return index

                def note(index):
                    self.assertTrue(peer_done.is_set())
                    noted.append(index)

                def callback(tx):
                    jobs = tuple(lambda database, transaction, guard, i=i:
                                 worker(i, database, transaction, guard) for i in range(2))
                    return _catalog_read_wave(db, tx, lambda: None, jobs, on_failure=note), []

                with gallery_deadline_scope(deadline+5), patch.object(db, "request", side_effect=request):
                    with self.assertRaises(Unavailable):
                        db.transact(callback, read_only=True)
                self.assertEqual([":beginTransaction", ":rollback"], calls)
                self.assertEqual([failed_index], noted)

    def test_catalog_wave_deadline_and_nested_calls_fail_closed(self):
        from threading import Barrier
        from unittest.mock import patch
        from firebase_library_source_snapshot import _catalog_read_wave
        from firestore_server import FirestoreError, gallery_deadline_scope

        db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture",
                       read_deadline=30, catalog_snapshot=True)
        started = []
        with gallery_deadline_scope(40), patch("firebase_library_source_snapshot.monotonic", return_value=31):
            with self.assertRaises(FirestoreError) as expired:
                _catalog_read_wave(db, TX, lambda: None, (lambda *_: started.append(1), lambda *_: started.append(2)))
        self.assertEqual("DEADLINE_EXCEEDED", expired.exception.code)
        self.assertEqual([], started)
        elapsed = [1]
        pair = Barrier(2, timeout=5)
        def slow(database, tx, guard):
            pair.wait()
            elapsed[0] = 31
            return "computed-before-deadline-check"
        with gallery_deadline_scope(40), patch("firebase_library_source_snapshot.monotonic", side_effect=lambda: elapsed[0]):
            with self.assertRaises(FirestoreError) as expired:
                _catalog_read_wave(db, TX, lambda: None, (slow, slow))
        self.assertEqual("DEADLINE_EXCEEDED", expired.exception.code)
        def nested(database, tx, guard):
            return _catalog_read_wave(database, tx, guard, (lambda *_: started.append(3),))
        with gallery_deadline_scope(40), patch("firebase_library_source_snapshot.monotonic", return_value=1):
            with self.assertRaises(Unavailable):
                _catalog_read_wave(db, TX, lambda: None, (nested, lambda *_: None))
        self.assertEqual([], started)

    def test_native_two_lane_round_never_commits_partial_cache_after_later_pair_fails(self):
        from threading import Barrier, Lock
        from time import monotonic
        from unittest.mock import patch
        from regular_native_read_batch import _NativeReadBatch, _NeedNativeReads
        from firestore_server import gallery_deadline_scope, gallery_read_deadline

        deadline = monotonic() + 20
        db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture",
                       read_deadline=deadline, catalog_snapshot=True)
        pngs = [("regularGalleryCanonicalPng", f"{i:064x}") for i in range(1, 4)]
        profile = ("regularGalleryCanonicalProfile", "c" * 64)
        replacement_head = ("regularGalleryReplacementHeads", "d" * 64)
        replacement_op = ("regularGalleryReplacementOperations", "e" * 64)
        paths = pngs + [profile, replacement_head, replacement_op]
        lock = Lock()
        seen = []
        first, second = Barrier(2, timeout=5), Barrier(2, timeout=5)

        def read(tx, *chunk, mask=None, require_complete=False):
            self.assertEqual(TX, tx)
            self.assertIsNone(mask)
            self.assertTrue(require_complete)
            self.assertEqual(deadline+5, gallery_read_deadline())
            self.assertTrue(allows_catalog_operation("POST", ":batchGet", {
                "transaction": tx, "documents": [db.path(path) for path in chunk]}))
            with lock:
                seen.append(chunk)
            if chunk[0][0] == "regularGalleryCanonicalPng":
                first.wait()
                return [Document(CREATED, {"png": b"fixture"}) for _ in chunk]
            if chunk[0] in (profile, replacement_head):
                second.wait()
                # Parent rejects this malformed profile only after both replies are joined.
                return [Document(CREATED, {"notProfile": b"bad"})] if chunk == (profile,) else [None]
            self.fail("a later pair must never start")

        batch = _NativeReadBatch(db, TX, lambda: None)
        with gallery_deadline_scope(deadline+5), patch.object(db, "read", side_effect=read):
            with self.assertRaises(_NeedNativeReads):
                batch.read(TX, *paths, require_complete=True)
            with self.assertRaises(Unavailable):
                batch.flush()
        self.assertCountEqual(seen, [tuple(pngs[:2]), tuple(pngs[2:]), (profile,), (replacement_head,)])
        self.assertEqual({}, batch.cache)
        self.assertEqual(0, batch.cache_bytes)


if __name__ == "__main__":
    unittest.main()
