"""Synthetic exact guest readTime transport: no live account, network or mutation."""
from hashlib import sha256
from io import BytesIO
import json
import os
from threading import Lock
from time import monotonic, sleep
import unittest
from unittest.mock import patch

from creator_portfolio_guest import make_creator_guest_wsgi
from firestore_server import Document, Firestore, FirestoreError, Timestamp, fields, gallery_deadline_scope
from render_wsgi import create_app, create_render_wsgi, _CREATOR_GUEST_RUNTIME, _CREATOR_PINNED_PORTFOLIO, _PREVIEW_RENDER
from test_creator_portfolio_guest import GuestCreatorReaderTest
from test_regular_gallery_delivery import AT, CREATED, UID, invoke

PIN = "2026-12-20T00:01:00.000000Z"


class PinnedGuestTransportTest(unittest.TestCase):
    fixture = GuestCreatorReaderTest.fixture
    get = GuestCreatorReaderTest.get
    json = GuestCreatorReaderTest.json

    def _wire(self, db, *, wrong_pin=False):
        lock = Lock()
        state = {"calls": [], "active": 0, "max": 0}

        def urlopen(request, *, timeout):
            self.assertTrue(0 < timeout <= 4)
            self.assertEqual(request.method, "POST")
            body = json.loads(request.data)
            self.assertNotIn("transaction", body)
            with lock:
                first = not state["calls"]
                state["calls"].append((request.full_url, body))
                state["active"] += 1
                state["max"] = max(state["max"], state["active"])
            try:
                sleep(0.004)  # deterministic overlap of a synthetic admitted two-wave read
                stamp = "2026-12-20T00:02:00.000000Z" if wrong_pin and not first else PIN
                if first:
                    self.assertNotIn("readTime", body)
                    self.assertEqual(body["documents"], [db.path(("config", "community"))])
                    self.assertEqual(body["mask"]["fieldPaths"], ["enabled", "publicReadEnabled"])
                else:
                    self.assertEqual(body["readTime"], PIN)
                if request.full_url.endswith(":batchGet"):
                    results = []
                    for name in body["documents"]:
                        row = next((row for path, row in db.rows.items() if db.path(path) == name), None)
                        if row is None:
                            results.append({"readTime": stamp, "missing": name})
                            continue
                        mask = body.get("mask", {}).get("fieldPaths", tuple(row.fields))
                        results.append({"readTime": stamp, "found": {"name": name, "createTime": CREATED,
                            "updateTime": row.version, "fields": fields({k: v for k, v in row.fields.items() if k in mask})}})
                else:
                    self.assertTrue(request.full_url.endswith(":runQuery"))
                    query = body["structuredQuery"]
                    col = query["from"][0]["collectionId"]
                    condition = query["where"]["fieldFilter"]
                    key = condition["field"]["fieldPath"]
                    values = ([condition["value"]["stringValue"]] if condition["op"] == "EQUAL"
                              else [v["stringValue"] for v in condition["value"]["arrayValue"]["values"]])
                    mask = {item["fieldPath"] for item in query["select"]["fields"]}
                    results = [{"readTime": stamp, "document": {"name": db.path(path), "createTime": CREATED,
                        "updateTime": row.version, "fields": fields({k: v for k, v in row.fields.items() if k in mask})}}
                        for path, row in db.rows.items() if path[0] == col and row.fields.get(key) in values]
                    if "orderBy" in query:
                        results.sort(key=lambda row: row["document"]["name"])
                        if "startAt" in query:
                            after = query["startAt"]["values"][0]["referenceValue"]
                            results = [row for row in results if row["document"]["name"] > after]
                    results = results[:query["limit"]] or [{"readTime": stamp}]
                return BytesIO(json.dumps(results).encode())
            finally:
                with lock:
                    state["active"] -= 1
        return urlopen, state

    def _app(self, db):
        def factory(alias, deadline):
            return Firestore("pointify-community-preview", oauth_token=lambda: "synthetic-bearer",
                             read_deadline=deadline, catalog_read_time=True, creator_guest_alias=alias)
        return create_render_wsgi(lambda *_: [], creator_guest=make_creator_guest_wsgi(lambda: db,
                                  enable_source_alias=True, enable_regular_share=True, portfolio_db_factory=factory))

    def test_complete_same_result_and_real_bounded_parallel_snapshot(self):
        db, alias, original = self.fixture()
        source = db.rows[("designs", UID + "_1")]
        for slot in (2, 3, 4):
            ident, nonce = UID + "_" + str(slot), f"{slot:064x}"
            head = {"schema": 1, "operationId": nonce, "committedAt": Timestamp(AT)}
            db.rows[("designs", ident)] = Document(source.version, source.fields | {"slot": str(slot)})
            db.rows[("regularGalleryHeads", ident)] = Document(AT, head)
            db.rows[("regularGalleryOperations", nonce)] = Document(AT, head | {"designId": ident, "action": "publish"})
            self.assertEqual(invoke(db, None, "finalize", slot=slot, creator_enrollment=True,
                                    body_override={"candidateNonce": nonce})[0], "200 OK")
        baseline = self.get(original, alias, "regular/latest")
        self.assertEqual(baseline[0], "200 OK")
        before = dict(db.rows)
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            actual = self.get(self._app(db), alias, "regular/latest")
        self.assertEqual(actual, baseline)
        self.assertEqual(state["max"], 2)
        self.assertEqual(len(json.loads(actual[2])["items"]), 4)
        self.assertTrue(all("readTime" in body for _, body in state["calls"][1:]))
        self.assertEqual(db.rows, before)

    def _add_expert(self, db, suffix, *, hidden=False):
        path, row = next((p, r) for p, r in db.rows.items() if p[0] == "expertV2PublicMedia")
        old_job, old = next((p[1], r) for p, r in db.rows.items() if p[0] == "expertV2TrustedJobs" and r.fields.get("publicationId") == path[1])
        key = row.fields["ownerKey"]
        job = key + "-" + suffix
        publication = sha256(job.encode("ascii")).hexdigest()
        db.rows[("expertV2PublicMedia", publication)] = Document(row.version, row.fields | ({"publicationVisibility":"hidden"} if hidden else {}))
        db.rows[("expertV2TrustedJobs", job)] = Document(old.version, old.fields | {"publicationId": publication})
        db.rows[("expertV2PrivateReviews", job)] = db.rows[("expertV2PrivateReviews", old_job)]
        return publication, job

    def test_exact_three_expert_attribution_batch_same_complete_revision_and_fewer_calls(self):
        db, alias, original = self.fixture()
        self._add_expert(db, "fixture-second")
        self._add_expert(db, "fixture-third")
        hidden, _ = self._add_expert(db, "fixture-hidden", hidden=True)
        before = dict(db.rows)
        baseline = [self.get(original, alias, path) for path in ("regular/latest", "expert/latest")]
        self.assertTrue(all(r[0] == "200 OK" for r in baseline))
        self.assertEqual(len(json.loads(baseline[1][2])["items"]), 3)
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            actual = self.get(self._app(db), alias, "regular/latest")
        self.assertEqual(actual, baseline[0])
        attribution = [body["structuredQuery"] for _, body in state["calls"]
                       if body.get("structuredQuery", {}).get("from") == [{"collectionId":"expertV2TrustedJobs"}]]
        query, = attribution
        ids = [v["stringValue"] for v in query["where"]["fieldFilter"]["value"]["arrayValue"]["values"]]
        self.assertEqual(len(ids), 3)
        self.assertNotIn(hidden, ids)
        self.assertEqual(query["limit"], 6)
        reviews = [body for _, body in state["calls"] if any("/expertV2PrivateReviews/" in name for name in body.get("documents", []))]
        proofs, = reviews
        self.assertEqual(len(proofs["documents"]), 3)
        self.assertEqual(proofs["mask"], {"fieldPaths":["ownerUid"]})
        from creator_guest_transport_scope import EXPERT_MEDIA
        media = [body for _, body in state["calls"]
                 if body.get("mask") == {"fieldPaths": list(EXPERT_MEDIA)}]
        self.assertEqual([len(body["documents"]) for body in media], [2, 1])
        self.assertEqual([name.rsplit("/", 1)[1] for body in media for name in body["documents"]], ids)
        self.assertGreater(state["calls"].index(next(c for c in state["calls"] if c[1] == media[0])),
                           state["calls"].index(next(c for c in state["calls"] if c[1] == proofs)))
        self.assertTrue(all("readTime" in body for _, body in state["calls"][1:]))
        self.assertEqual(db.rows, before)
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.get(self._app(db), alias, "expert/latest"), baseline[1])

    def test_six_media_fit_original_budget_with_three_exact_pairs(self):
        from creator_portfolio_guest import read_creator_page
        from creator_guest_transport_scope import EXPERT_MEDIA
        from expert_media_ingest import MAX_BYTES

        db, alias, original = self.fixture()
        for i in range(5):
            self._add_expert(db, "fixture-latency-" + str(i))
        baseline = json.loads(self.get(original, alias, "regular/latest")[2])
        elapsed = [0.]
        base_wire, state = self._wire(db)
        media = []

        # Model a fixed per-call cost and a 3-second asset exchange. These
        # synthetic timing values intentionally make the old singleton path
        # exceed 20s but are not assertions about actual live latency.
        def wire(request, *, timeout):
            body = json.loads(request.data)
            elapsed[0] += .15
            if body.get("mask") == {"fieldPaths": list(EXPERT_MEDIA)}:
                elapsed[0] += 3.0
                media.append(body)
            data = base_wire(request, timeout=timeout)
            if body.get("mask") == {"fieldPaths": list(EXPERT_MEDIA)}:
                # Firestore batchGet can return records out of request order.
                return BytesIO(json.dumps(json.loads(data.read())[::-1]).encode())
            return data

        deadline = monotonic() + 10
        client = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic-bearer",
                           read_deadline=deadline, catalog_read_time=True, creator_guest_alias=alias)
        with gallery_deadline_scope(deadline), patch("firestore_server.urlopen", side_effect=wire):
            actual = read_creator_page(client, alias, "regular", None, clock=lambda: elapsed[0])
        self.assertEqual(actual, baseline)
        self.assertEqual([len(body["documents"]) for body in media], [2, 2, 2])
        self.assertLess(elapsed[0], 20)
        self.assertGreater(elapsed[0] + 3 * 3.15, 20)  # old 6 single-request path
        self.assertLess(2 * (4 * ((MAX_BYTES + 2) // 3) + 4_096), 1_048_576)
        self.assertTrue(all(body["readTime"] == PIN for body in media))
        self.assertLessEqual(state["max"], 2)  # no new concurrency

    def test_media_pair_denied_before_attribution_and_cleared_after(self):
        from creator_portfolio_guest import _scan_expert
        from creator_guest_transport_scope import EXPERT_MEDIA, allows_creator_guest_operation

        db, alias, _ = self.fixture()
        self._add_expert(db, "fixture-other")
        hidden, _ = self._add_expert(db, "fixture-hidden", hidden=True)
        deadline = monotonic() + 10
        client = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic-bearer",
                           read_deadline=deadline, catalog_read_time=True, creator_guest_alias=alias)
        owner_key = sha256(UID.encode("ascii")).hexdigest()
        base_wire, state = self._wire(db)
        inspected = []
        def wire(request, *, timeout):
            body = json.loads(request.data)
            if body.get("mask") == {"fieldPaths": list(EXPERT_MEDIA)}:
                docs = body["documents"]
                deps = client.creator_guest_dependencies
                self.assertEqual(len(deps.expert_media_pair), 2)
                self.assertEqual(tuple(name.rsplit("/", 1)[1] for name in docs), deps.expert_media_pair)
                # During the admitted pair, the only permitted exact media
                # selector is that complete pair, never subset/foreign/mask.
                def allows(names, mask=EXPERT_MEDIA):
                    return allows_creator_guest_operation("POST", ":batchGet",
                        {"transaction": "fixture", "documents": names, "mask": {"fieldPaths": list(mask)}},
                        alias=alias, owner=UID, deps=deps)
                self.assertTrue(allows(docs))
                self.assertFalse(allows(docs[:1]))
                self.assertFalse(allows(docs[::-1]))
                self.assertFalse(allows([docs[0], docs[0]]))
                self.assertFalse(allows([docs[0], db.path(("expertV2PublicMedia", "f"*64))]))
                self.assertFalse(allows([docs[0], db.path(("expertV2PublicMedia", hidden))]))
                self.assertFalse(allows(docs, (*EXPERT_MEDIA, "foreignField")))
                inspected.append(docs)
            return base_wire(request, timeout=timeout)

        def test(tx):
            client.bind_creator_guest_enrollment_uid(UID, tx)
            client.bind_creator_guest_enrollment_generation(UID, 1740000000000, tx)
            client.bind_creator_guest_owner(alias, UID, tx)
            rows = [r for r in _scan_expert(client, tx, owner_key, lambda: None) if r[0] != hidden]
            paths = [("expertV2PublicMedia", r[0]) for r in rows]
            client.bind_creator_guest_expert_batch(rows, owner_key, tx)
            n = len(state["calls"])
            with self.assertRaises(FirestoreError):
                client.read(tx, *paths, mask=list(EXPERT_MEDIA), require_complete=True)
            self.assertEqual(len(state["calls"]), n)
            self.assertEqual(len(list(client.read_creator_guest_expert_media(
                tx, rows, owner_key, lambda: None, note=lambda _: None))), 2)
            n = len(state["calls"])
            with self.assertRaises(FirestoreError):
                client.read(tx, *paths, mask=list(EXPERT_MEDIA), require_complete=True)
            self.assertEqual(len(state["calls"]), n)
            self.assertEqual(client.creator_guest_dependencies.expert_media_pair, ())
            self.assertEqual(client.creator_guest_dependencies.expert_batch, ())
            return None, []
        with gallery_deadline_scope(deadline), patch("firestore_server.urlopen", side_effect=wire):
            client.transact(test, read_only=True)
        self.assertEqual(len(inspected), 1)

    def test_media_pair_faults_fail_closed_without_split_or_replay(self):
        from urllib.error import HTTPError
        from creator_guest_transport_scope import EXPERT_MEDIA
        for fault in ("timeout", "typed-upstream-timeout", "cap", "partial", "duplicate",
                      "foreign", "wrong-pin", "changed-version", "bad-digest", "missing", "extra-field"):
            with self.subTest(fault=fault):
                db, alias, _ = self.fixture()
                self._add_expert(db, "fixture-next")
                self._add_expert(db, "fixture-third")
                base_wire, state = self._wire(db)
                attempts = []
                def wire(request, *, timeout):
                    body = json.loads(request.data)
                    if body.get("mask") != {"fieldPaths": list(EXPERT_MEDIA)}:
                        return base_wire(request, timeout=timeout)
                    attempts.append(body)
                    self.assertEqual(len(body["documents"]), 2)
                    if fault == "timeout":
                        raise TimeoutError("synthetic unavailable")
                    if fault == "typed-upstream-timeout":
                        raise HTTPError(request.full_url, 504, "synthetic", {},
                                        BytesIO(b'{"error":{"status":"DEADLINE_EXCEEDED"}}'))
                    if fault == "cap":
                        return BytesIO(b"x" * 1_048_577)
                    result = json.loads(base_wire(request, timeout=timeout).read())
                    if fault == "partial":
                        result.pop()
                    elif fault == "duplicate":
                        result[1] = result[0]
                    elif fault == "foreign":
                        result[1]["found"]["name"] = db.path(("expertV2PublicMedia", "f"*64))
                    elif fault == "wrong-pin":
                        result[1]["readTime"] = "2026-12-20T00:02:00.000000Z"
                    elif fault == "changed-version":
                        result[1]["found"]["updateTime"] = "2026-12-20T00:00:00.000000Z"
                    elif fault == "bad-digest":
                        result[1]["found"]["fields"]["sha256"] = {"stringValue": "f"*64}
                    elif fault == "missing":
                        result[1] = {"readTime": PIN, "missing": result[1]["found"]["name"]}
                    elif fault == "extra-field":
                        result[1]["found"]["fields"]["unrequested"] = {"stringValue": "synthetic"}
                    return BytesIO(json.dumps(result).encode())
                with patch("firestore_server.urlopen", side_effect=wire):
                    status, body = self.json(self._app(db), alias, "regular/latest")
                self.assertIn(status, ("503 Service Unavailable", "404 Not Found"))
                self.assertIn(body, ({"status":"unavailable"}, {"status":"not_found"}))
                self.assertEqual(len(attempts), 1)

    def test_expert_batch_denies_forged_hidden_unscanned_duplicate_wrong_owner_and_pin(self):
        from creator_portfolio_guest import _scan_expert
        db, alias, _ = self.fixture()
        self._add_expert(db, "fixture-next")
        hidden, _ = self._add_expert(db, "fixture-hidden", hidden=True)
        deadline = monotonic() + 10
        client = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic-bearer", read_deadline=deadline,
                           catalog_read_time=True, creator_guest_alias=alias)
        wire, state = self._wire(db)
        owner_key = sha256(UID.encode("ascii")).hexdigest()
        def test(tx):
            client.bind_creator_guest_enrollment_uid(UID, tx)
            client.bind_creator_guest_enrollment_generation(UID, 1740000000000, tx)
            client.bind_creator_guest_owner(alias, UID, tx)
            rows = _scan_expert(client, tx, owner_key, lambda: None)
            visible = [r for r in rows if r[0] != hidden]
            h, = [r for r in rows if r[0] == hidden]
            first = visible[0]
            count = len(state["calls"])
            for alleged, key, pin in (([h], owner_key, tx), ([("f"*64, *first[1:])], owner_key, tx),
                                      ([first, first], owner_key, tx), (visible, "f"*64, tx), (visible, owner_key, "wrong"),
                                      ([(first[0], "2000-01-01T00:00:00Z", *first[2:])], owner_key, tx)):
                with self.assertRaises(FirestoreError):
                    client.bind_creator_guest_expert_batch(alleged, key, pin)
            self.assertEqual(len(state["calls"]), count)
            client.bind_creator_guest_expert_batch(visible, owner_key, tx)
            # Even after admission the transport never allows another arbitrary ID.
            query = {"transaction":tx, "structuredQuery":{"from":[{"collectionId":"expertV2TrustedJobs"}],
                     "select":{"fields":[{"fieldPath":k} for k in ("status","owner","publicationId")]},
                     "where":{"fieldFilter":{"field":{"fieldPath":"publicationId"}, "op":"IN",
                              "value":{"arrayValue":{"values":[{"stringValue":first[0]},{"stringValue":"f"*64}]}}}}, "limit":4}}
            with self.assertRaises(FirestoreError):
                client.request("POST", ":runQuery", query)
            with self.assertRaises(FirestoreError):
                client.read(tx, ("expertV2PrivateReviews", owner_key+"-foreign"), mask=["ownerUid"], require_complete=True)
            self.assertEqual(len(state["calls"]), count)
            return None, []
        with gallery_deadline_scope(deadline), patch("firestore_server.urlopen", side_effect=wire):
            client.transact(test, read_only=True)

    def test_expert_duplicate_attribution_fails_without_review_or_media_read(self):
        db, alias, _ = self.fixture()
        ident, job = self._add_expert(db, "fixture-next")
        row = db.rows[("expertV2TrustedJobs", job)]
        db.rows[("expertV2TrustedJobs", job+"-duplicate")] = row
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.json(self._app(db), alias, "regular/latest"), ("404 Not Found", {"status":"not_found"}))
        self.assertFalse(any("/expertV2PrivateReviews/" in name or "/expertV2PublicMedia/" in name
                             for _, body in state["calls"] for name in body.get("documents", [])))

    def test_expert_batch_timeout_and_wrong_pin_have_finite_masked_phase_no_retry(self):
        for wrong_pin in (False, True):
            db, alias, _ = self.fixture()
            self._add_expert(db, "fixture-next")
            base_wire, state = self._wire(db)
            selected = []
            def wire(request, *, timeout):
                body = json.loads(request.data)
                query = body.get("structuredQuery", {})
                if query.get("from") == [{"collectionId":"expertV2TrustedJobs"}]:
                    selected.append(query)
                    if not wrong_pin:
                        raise TimeoutError("synthetic unavailable")
                    raw = base_wire(request, timeout=timeout)
                    records = json.loads(raw.read())
                    for record in records:
                        record["readTime"] = "2026-12-20T00:02:00.000000Z"
                    return BytesIO(json.dumps(records).encode())
                return base_wire(request, timeout=timeout)
            with patch("firestore_server.urlopen", side_effect=wire), self.assertLogs("creator_portfolio_guest", level="WARNING") as logs:
                self.assertEqual(self.json(self._app(db), alias, "regular/latest"),
                                 ("503 Service Unavailable", {"status":"unavailable"}))
            self.assertEqual(len(selected), 1)
            self.assertEqual(len(logs.output), 1)
            self.assertIn("phase=expert-attribution-query", logs.output[0])
            self.assertNotIn("synthetic unavailable", logs.output[0])
            self.assertFalse(any("/expertV2PrivateReviews/" in name or "/expertV2PublicMedia/" in name
                                 for _, body in state["calls"] for name in body.get("documents", [])))

    def test_wrong_pin_denies_without_partial_output_or_replay(self):
        db, alias, _ = self.fixture()
        wire, state = self._wire(db, wrong_pin=True)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.json(self._app(db), alias, "regular/latest"),
                             ("503 Service Unavailable", {"status": "unavailable"}))
        self.assertEqual(len(state["calls"]), 2)

    def test_wrong_owner_query_write_and_deadline_denied_before_network(self):
        from creator_guest_transport_scope import allows_creator_guest_operation
        db, alias, _ = self.fixture()
        prefix = db.prefix + "/"
        body = {"transaction": "fixture", "documents": [prefix + "designs/Other_1"]}
        self.assertFalse(allows_creator_guest_operation("POST", ":batchGet", body, alias=alias, owner=UID))
        self.assertFalse(allows_creator_guest_operation("POST", ":commit", {"transaction": "fixture", "writes": []}, alias=alias, owner=UID))
        self.assertFalse(allows_creator_guest_operation("POST", ":runQuery", {"transaction": "fixture", "structuredQuery": {"from": [{"collectionId": "designs"}]}}, alias=alias, owner=UID))
        self.assertFalse(allows_creator_guest_operation("POST", ":batchGet", {"transaction": "fixture", "documents": [prefix+"profiles/Other"]}, alias=alias, owner=UID))
        deadline = monotonic() + 10
        client = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic-bearer", read_deadline=deadline,
                           catalog_read_time=True, creator_guest_alias=alias)
        with gallery_deadline_scope(deadline), patch("firestore_server.monotonic", return_value=deadline), patch("firestore_server.urlopen") as opening:
            with self.assertRaises(FirestoreError):
                client.transact(lambda _: (None, []), read_only=True)
            opening.assert_not_called()

    def test_mount_gate_default_off_and_exact_runtime(self):
        for preview, env, expected in ((True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1"}, False),
            (True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1", _CREATOR_PINNED_PORTFOLIO: "1"}, True),
            (True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1", _CREATOR_PINNED_PORTFOLIO: "01"}, False),
            (True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1", _CREATOR_PINNED_PORTFOLIO: "1", "RENDER_SERVICE_ID": "other"}, False),
            (False, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1", _CREATOR_PINNED_PORTFOLIO: "1"}, False)):
            with self.subTest(preview=preview, expected=expected), patch.dict(os.environ, env, clear=True), \
                    patch("render_wsgi.enabled", return_value=preview), patch("render_wsgi.staged_worker"), \
                    patch("creator_portfolio_guest.make_creator_guest_wsgi") as mount:
                self.assertTrue(callable(create_app()))
                self.assertEqual(bool(mount.called and mount.call_args.kwargs["portfolio_db_factory"] is not None), expected)

    def test_image_and_selected_expert_keep_existing_route_factory(self):
        db, alias, original = self.fixture()
        status, data = self.json(original, alias, "regular/latest")
        self.assertEqual(status, "200 OK")
        item, = data["items"]
        app = self._app(db)
        path, row = next((path, row) for path, row in db.rows.items() if path[0] == "expertV2PublicMedia")
        with patch("firestore_server.urlopen") as opening:
            self.assertEqual(self.get(app, alias, "regular/"+item["id"]+".png"),
                             self.get(original, alias, "regular/"+item["id"]+".png"))
            self.assertEqual(self.json(app, "source", "expert/"+path[1]+"/"+row.fields["sha256"])[0], "200 OK")
            opening.assert_not_called()

    def test_exact_legacy_alias_still_resolves_canonical_owner_and_fails_closed(self):
        db, alias, original = self.fixture()
        legacy, item = "e" * 32, "d" * 32
        generation = db.rows[("communityAccountErasureAccountGenerations", UID)].fields["createdAtMs"]
        config = db.rows[("config", "community")]
        db.rows[("config", "community")] = Document(config.version, config.fields | {"publicCreatorSplitEnabled": True})
        path = ("designs", UID+"_1")
        source = db.rows[path]
        db.rows[path] = Document(source.version, source.fields | {"title": "Pointer 1"})
        generation_fields = {"schema": 1, "uid": UID, "generation": generation,
                             "vectorMarker": False, "ownerMarker": False}
        db.rows[("publicCreatorIndexBindings", legacy)] = Document(AT, generation_fields | {"items": [item]})
        db.rows[("publicCreatorProfiles", legacy)] = Document(AT, {"alias": legacy, "name": "@lunar_otter_1234", "items": [item]})
        db.rows[("publicCreatorIndexBindings", legacy, "items", item)] = Document(AT, generation_fields | {
            "slot": "1", "publishedAt": source.fields["publishedAt"]})
        db.rows[("publicCreatorProfiles", legacy, "items", item)] = Document(AT, {"id": item, "title": "Pointer 1"})
        baseline = self.get(original, legacy, "regular/latest")
        self.assertEqual(baseline[0], "200 OK")
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.get(self._app(db), legacy, "regular/latest"), baseline)
        self.assertTrue(any(db.path(("creatorPortfolioAliasEnrollments", alias)) in body.get("documents", [])
                            for _, body in state["calls"]))
        _, erase = __import__('firestore_server').native_erasure_operation_path(UID)
        db.rows[("communityAccountErasureOwnerFences", erase)] = Document(AT, {})
        wire, _ = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.json(self._app(db), legacy, "regular/latest"),
                             ("404 Not Found", {"status": "not_found"}))

    def test_enrollment_and_expert_reads_are_bound_not_generic(self):
        from creator_guest_transport_scope import allows_creator_guest_operation, EXPERT_MEDIA
        db, alias, _ = self.fixture()
        payload = lambda *p: {"transaction": "fixture", "documents": [db.path(p)]}
        self.assertTrue(allows_creator_guest_operation("POST", ":batchGet", payload("creatorPortfolioAliasEnrollments", alias), alias=alias, owner=None))
        self.assertFalse(allows_creator_guest_operation("POST", ":batchGet", payload("creatorPortfolioAliasEnrollments", "f"*32), alias=alias, owner=None))
        private = payload("creatorPortfolioOwnerEnrollments", "f"*64)
        self.assertFalse(allows_creator_guest_operation("POST", ":batchGet", private, alias=alias, owner=None))
        request = payload("expertV2PublicMedia", "f"*64) | {"mask": {"fieldPaths": list(EXPERT_MEDIA)}}
        self.assertFalse(allows_creator_guest_operation("POST", ":batchGet", request, alias=alias, owner=UID, publication="e"*64))
        self.assertTrue(allows_creator_guest_operation("POST", ":batchGet", request, alias=alias, owner=UID, publication="f"*64))
        request["mask"]["fieldPaths"].append("ownerUid")
        self.assertFalse(allows_creator_guest_operation("POST", ":batchGet", request, alias=alias, owner=UID, publication="f"*64))

    def test_unregistered_opaque_native_dependencies_denied_before_urlopen(self):
        from creator_guest_transport_scope import CreatorGuestDependencies, allows_creator_guest_operation
        db, alias, _ = self.fixture()
        classes = ("regularGalleryStableReverse", "regularGalleryOperations", "regularGalleryFinalOperations",
                   "regularGalleryCurrent", "regularGalleryCanonicalPng", "regularGalleryCanonicalProfile",
                   "regularGalleryReplacementHeads", "regularGalleryReplacementOperations", "regularGalleryLegacyDerived")
        deps = CreatorGuestDependencies()
        deps.bind_owner(UID, 1740000000000)
        for col in classes:
            alleged = {"transaction": "fixture", "documents": [db.path((col, "f"*64))]}
            self.assertFalse(allows_creator_guest_operation("POST", ":batchGet", alleged, alias=alias, owner=UID, deps=deps), col)
        deadline = monotonic() + 10
        client = Firestore("pointify-community-preview", oauth_token=lambda: "synthetic-bearer", read_deadline=deadline,
                           catalog_read_time=True, creator_guest_alias=alias)
        wire, state = self._wire(db)
        def denied(tx):
            client.bind_creator_guest_enrollment_uid(UID, tx)
            client.bind_creator_guest_enrollment_generation(UID, 1740000000000, tx)
            client.bind_creator_guest_owner(alias, UID, tx)
            with self.assertRaises(FirestoreError):
                client.bind_creator_guest_expert("f"*64, sha256(UID.encode("ascii")).hexdigest(), tx)
            for col in classes:
                with self.assertRaises(FirestoreError):
                    client.read(tx, (col, "f"*64), require_complete=True)
            return None, []
        with gallery_deadline_scope(deadline), patch("firestore_server.urlopen", side_effect=wire):
            client.transact(denied, read_only=True)
        self.assertEqual(len(state["calls"]), 1)  # only strong config anchor, never alleged IDs

    def _assert_only_masked(self, state, db, path, mask):
        requests = [body for _, body in state["calls"] if db.path(path) in body.get("documents", [])]
        self.assertEqual(len(requests), 1)
        self.assertEqual(requests[0]["mask"]["fieldPaths"], list(mask))

    def test_forged_stable_and_raw_nonce_never_read_foreign_unmasked_rows(self):
        from creator_guest_transport_scope import REVERSE_MASK, RECEIPT_MASK
        from regular_firestore_contract import resolve_regular_links
        db, alias, _ = self.fixture()
        ident = UID+"_1"
        binding_path, binding = next((p, row) for p, row in db.rows.items()
                                     if p[0] == "regularGalleryStableSlots" and row.fields["designId"] == ident)
        head_path = ("regularGalleryHeads", ident)
        head = db.rows[head_path]
        for kind in ("stable", "nonce"):
            with self.subTest(kind=kind):
                db.rows[binding_path] = binding
                db.rows[head_path] = head
                foreign = "f"*64 if kind == "stable" else "e"*64
                if kind == "stable":
                    path = ("regularGalleryStableReverse", foreign)
                    db.rows[binding_path] = Document(binding.version, binding.fields | {"stableId": foreign})
                    db.rows[path] = Document(binding.version, {"schema": 1, "bindingKey": "a"*64, "secret": "must not read"})
                    mask = REVERSE_MASK
                else:
                    path = ("regularGalleryOperations", foreign)
                    db.rows[head_path] = Document(head.version, head.fields | {"operationId": foreign})
                    links = resolve_regular_links(ident, binding.fields["authGeneration"], foreign, head.version)
                    db.rows[binding_path] = Document(binding.version, binding.fields | {"incarnation": links.work.incarnation,
                                                        "operationId": links.work.operation})
                    db.rows[path] = Document(head.version, head.fields | {"operationId": foreign, "designId": "Other_1",
                                                                           "action": "publish", "secret": "must not read"})
                    mask = RECEIPT_MASK
                wire, state = self._wire(db)
                with patch("firestore_server.urlopen", side_effect=wire):
                    self.assertEqual(self.json(self._app(db), alias, "regular/latest"),
                                     ("503 Service Unavailable", {"status": "unavailable"}))
                self._assert_only_masked(state, db, path, mask)
                self.assertFalse(any(not body.get("mask") and any("regularGalleryCanonical" in n for n in body.get("documents", []))
                                     for _, body in state["calls"]))
                del db.rows[path]

    def test_forged_replacement_nonce_reads_identity_only_then_rejects(self):
        from creator_guest_transport_scope import REPLACEMENT_MASK
        db, alias, _ = self.fixture()
        binding = next(row for p, row in db.rows.items() if p[0] == "regularGalleryStableSlots")
        stable = binding.fields["stableId"]
        nonce = "d"*64
        head = {"schema": 1, "stableId": stable, "operationId": nonce, "committedAt": Timestamp(AT)}
        db.rows[("regularGalleryReplacementHeads", stable)] = Document(AT, head)
        path = ("regularGalleryReplacementOperations", nonce)
        db.rows[path] = Document(AT, head | {"stableId": "e"*64, "incarnation": "f"*64, "generation": 1,
            "previousVersion": CREATED, "png": b"foreign confidential bytes", "profile": b"foreign profile"})
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.json(self._app(db), alias, "regular/latest"),
                             ("503 Service Unavailable", {"status": "unavailable"}))
        self._assert_only_masked(state, db, path, REPLACEMENT_MASK)

    def test_legacy_item_and_sidecar_are_exact_causal_sets(self):
        from creator_guest_transport_scope import CreatorGuestDependencies, allows_creator_guest_operation
        from firebase_library_legacy_witness import LegacyRegularWitness
        from firebase_library_legacy_assets import _path
        db, alias, _ = self.fixture()
        deps = CreatorGuestDependencies()
        item = "a"*32
        def allows(paths, **kw):
            return allows_creator_guest_operation("POST", ":batchGet", {"transaction": "fixture", "documents": [db.path(p) for p in paths]}, alias=alias, deps=deps, **kw)
        nested = lambda value: (("publicCreatorIndexBindings", alias, "items", value), ("publicCreatorProfiles", alias, "items", value))
        self.assertFalse(allows(nested(item), owner=None))
        deps.items([item])
        self.assertTrue(allows(nested(item), owner=None))
        self.assertFalse(allows(nested("b"*32), owner=None))
        data = b"canonical legacy profile"
        deps.bind_owner(UID, 1740000000000)
        deps.slot(UID, UID+"_1", AT, AT)
        witness = LegacyRegularWitness(UID+"_1", AT, CREATED, AT, data, sha256(data).hexdigest())
        self.assertFalse(allows((_path(witness),), owner=UID))
        deps.legacy(witness)
        self.assertTrue(allows((_path(witness),), owner=UID))
        self.assertFalse(allows((("regularGalleryLegacyDerived", "f"*64),), owner=UID))

    def test_verified_replacement_keeps_exact_bytes_after_identity_readback(self):
        from PIL import Image
        from regular_commit_prepare import _digests
        from regular_firestore_contract import _canonical_regular_profile
        from creator_guest_transport_scope import REPLACEMENT_MASK
        from test_regular_gallery_delivery import fixture_render
        db, alias, original = self.fixture()
        source_path = ("designs", UID+"_1")
        source = db.rows[source_path]
        ident2, nonce2 = UID+"_2", "2"*64
        seed = {"schema": 1, "operationId": nonce2, "committedAt": Timestamp(AT)}
        db.rows[("designs", ident2)] = Document(source.version, source.fields | {"slot": "2"})
        db.rows[("regularGalleryHeads", ident2)] = Document(AT, seed)
        db.rows[("regularGalleryOperations", nonce2)] = Document(AT, seed | {"designId": ident2, "action": "publish"})
        self.assertEqual(invoke(db, None, "finalize", slot=2, creator_enrollment=True,
                                body_override={"candidateNonce": nonce2})[0], "200 OK")
        binding = next(row.fields for path, row in db.rows.items() if path[0] == "regularGalleryStableSlots" and row.fields["designId"] == source_path[1])
        revision = "2026-12-20T00:00:10Z"
        updated = source.fields | {"updatedAt": Timestamp(revision), "pointer": source.fields["pointer"] | {"size": 25}}
        profile = _canonical_regular_profile(updated)
        frame = Image.open(BytesIO(fixture_render())).copy()
        frame.putpixel((20,20), (255,255,255,255))
        output = BytesIO(); frame.save(output, format="PNG")
        png = output.getvalue(); png_sha, pixels_sha = _digests(png)
        nonce = "a"*64
        head = {"schema": 1, "stableId": binding["stableId"], "operationId": nonce, "committedAt": Timestamp(revision)}
        db.rows[source_path] = Document(revision, updated)
        db.rows[("regularGalleryReplacementHeads", binding["stableId"])] = Document(revision, head)
        path = ("regularGalleryReplacementOperations", nonce)
        db.rows[path] = Document(revision, head | {"incarnation": binding["incarnation"], "generation": binding["authGeneration"],
            "previousVersion": source.version, "profile": profile, "profileSha256": sha256(profile).hexdigest(),
            "png": png, "pngSha256": png_sha, "pixelSha256": pixels_sha})
        baseline = self.get(original, alias, "regular/latest")
        self.assertEqual(baseline[0], "200 OK")
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.get(self._app(db), alias, "regular/latest"), baseline)
        calls = [body for _, body in state["calls"] if db.path(path) in body.get("documents", [])]
        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[0]["mask"]["fieldPaths"], list(REPLACEMENT_MASK))
        self.assertNotIn("mask", calls[1])
        self.assertIn(png_sha, {item["imageSha256"] for item in json.loads(baseline[2])["items"]})

    def test_parallel_guest_batch_does_not_admit_forged_reverse(self):
        from creator_guest_transport_scope import REVERSE_MASK
        db, alias, _ = self.fixture()
        source = db.rows[("designs", UID+"_1")]
        ident, nonce = UID+"_2", "2"*64
        head = {"schema": 1, "operationId": nonce, "committedAt": Timestamp(AT)}
        db.rows[("designs", ident)] = Document(source.version, source.fields | {"slot": "2"})
        db.rows[("regularGalleryHeads", ident)] = Document(AT, head)
        db.rows[("regularGalleryOperations", nonce)] = Document(AT, head | {"designId": ident, "action": "publish"})
        self.assertEqual(invoke(db, None, "finalize", slot=2, creator_enrollment=True,
                                body_override={"candidateNonce": nonce})[0], "200 OK")
        binding_path, binding = next((p, row) for p, row in db.rows.items()
                                     if p[0] == "regularGalleryStableSlots" and row.fields["designId"] == ident)
        foreign = "f"*64
        path = ("regularGalleryStableReverse", foreign)
        db.rows[binding_path] = Document(binding.version, binding.fields | {"stableId": foreign})
        db.rows[path] = Document(binding.version, {"schema": 1, "bindingKey": "a"*64, "secret": "masked only"})
        wire, state = self._wire(db)
        with patch("firestore_server.urlopen", side_effect=wire):
            self.assertEqual(self.json(self._app(db), alias, "regular/latest"), ("503 Service Unavailable", {"status": "unavailable"}))
        self._assert_only_masked(state, db, path, REVERSE_MASK)
        self.assertEqual(state["max"], 2)
