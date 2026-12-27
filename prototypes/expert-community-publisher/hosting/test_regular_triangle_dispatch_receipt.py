"""Networkless fixture for versioned Triangle dispatch/bound callback seam."""
from email.message import Message
from io import BytesIO
import json
import unittest
from unittest.mock import Mock, patch

import regular_downstream_outcome as original
import regular_triangle_continuation_contract as contract
import regular_triangle_dispatch_receipt as dispatch
import test_regular_triangle_continuation_contract as base


class Response:
    def __init__(self, body, *, status=200, url=None, headers=None, lost=False):
        self.body = BytesIO(body)
        self.status = status
        self.url = dispatch.sender.DISPATCH if url is None else url
        self.headers = Message()
        for name, value in (("Content-Type", "application/json; charset=utf-8"),
                            ("Content-Length", str(len(body)))) if headers is None else headers:
            self.headers[name] = value
        self.lost = lost

    def geturl(self):
        return self.url

    def read(self, size):
        return self.body.read(size)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        if self.lost:
            raise OSError("synthetic lost response")


class TriangleDispatchFixtureTest(base.TriangleContinuationContractTest):
    def setUp(self):
        super().setUp()
        self.event = self.db.transact(lambda tx: (original._current(self.db, tx, self.raw), []), read_only=True)
        self.run_value = int(self.run.run_id)
        self.data = {"workflow_run_id": self.run_value,
            "run_url": dispatch.sender.API + "/repos/" + dispatch.sender.REPOSITORY + "/actions/runs/" + self.run.run_id,
            "html_url": "https://github.com/" + dispatch.sender.REPOSITORY + "/actions/runs/" + self.run.run_id}
        self.body = json.dumps(self.data).encode("ascii")
        self.key_loader = Mock(return_value=b"synthetic-only")
        self.posts = []
        active = patch.object(dispatch.sender.jwt, "encode", return_value="synthetic-assertion")
        active.start()
        self.addCleanup(active.stop)

    def callback_env(self, run=None, source=None):
        body = json.dumps({"wire": json.loads(self.raw),
            "runId": self.run.run_id if run is None else run,
            "source": contract.SOURCE if source is None else source, "phase": "begun"}).encode("ascii")
        return {"PATH_INFO": dispatch.receiver.ROUTE, "REQUEST_METHOD": "POST",
                "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(body)),
                "HTTP_AUTHORIZATION": "Bearer synthetic", "wsgi.input": BytesIO(body)}

    def callback(self, run=None, source=None, *, verified=True):
        with patch.object(dispatch.receiver, "_verify", return_value=verified) as verifier:
            result = dispatch.admit_begin_callback(self.db, self.callback_env(run, source), object(), enabled=True)
        if source is None and (run is None or int(run) > int(contract.OLD_RUN)):
            self.assertEqual(verifier.call_count, 1)
            self.assertEqual(verifier.call_args.kwargs["required"]["run_id"], self.run.run_id if run is None else run)
            self.assertEqual(verifier.call_args.kwargs["required"]["sha"], contract.SOURCE)
            self.assertEqual(verifier.call_args.kwargs["required"]["actor_id"], contract.ACTOR)
            self.assertEqual(verifier.call_args.kwargs["required"]["workflow_ref"], contract.WORKFLOW)
            self.assertEqual(verifier.call_args.kwargs["required"]["run_attempt"], "1")
        self.check_original()
        return result

    def transport(self, response, *, early=False):
        def post(request, timeout):
            self.assertEqual(timeout, 4)
            self.assertEqual(request.get_method(), "POST")
            self.assertEqual(dict((k.lower(), v) for k,v in request.header_items())["x-github-api-version"],
                             "2026-03-10")
            self.posts.append((request.full_url, json.loads(request.data)))
            if request.full_url == dispatch.sender.INSTALL:
                self.assertEqual(self.db.rows[self.companion].fields["phase"], "claimed")
                self.assertEqual(self.posts[-1][1], {"repository_ids": [dispatch.sender.REPO_ID],
                                                       "permissions": {"actions": "write"}})
                return Response(json.dumps({"token": "ghs_" + "x" * 32,
                    "permissions": {"actions": "write"},
                    "repositories": [{"id": dispatch.sender.REPO_ID, "full_name": dispatch.sender.REPOSITORY}]}).encode(),
                    status=201, url=dispatch.sender.INSTALL)
            self.assertEqual(request.full_url, dispatch.sender.DISPATCH)
            self.assertEqual(self.posts[-1][1], {"ref": "main", "inputs": {"event": self.raw}})
            if early:
                self.assertFalse(self.callback())
                self.assertEqual(self.db.rows[self.companion].fields["phase"], "claimed")
            if isinstance(response, Exception):
                raise response
            return response
        return post

    def send(self, response, *, enabled=True, early=False):
        result = dispatch.dispatch_once(self.db, self.event, self.admission, enabled=enabled,
            open_request=self.transport(response, early=early), load_key=self.key_loader, clock=lambda: 1_700_000_000)
        self.check_original()
        return result

    def test_dispatch_exact_response_only_and_callback_match(self):
        self.assertFalse(self.send(Response(self.body), enabled=False))
        self.key_loader.assert_not_called()
        self.assertEqual(self.posts, [])
        self.assertTrue(self.send(Response(self.body), early=True))
        self.assertEqual(len(self.posts), 2)
        row = self.db.rows[self.companion].fields
        self.assertEqual(row["phase"], "bound")
        self.assertEqual(row["runId"], self.run.run_id)
        self.assertEqual(row["dispatchDigest"], dispatch._receipt(Response(self.body), self.raw).receipt_digest)
        self.assertFalse(self.callback(verified=False))
        self.assertFalse(self.callback(run=str(self.run_value + 1)))
        self.assertFalse(self.callback(source="0" * 40))
        self.assertFalse(self.callback(run=contract.OLD_RUN))
        self.assertTrue(self.callback())
        self.assertFalse(self.callback())
        self.assertEqual(self.db.rows[self.companion].fields["phase"], "begun")
        self.assertFalse(self.send(Response(self.body)))
        self.assertEqual(len(self.posts), 2)
        self.key_loader.assert_called_once()

    def test_receipt_rejects_bad_shape_and_framing(self):
        good = {"Content-Type": "application/json", "Content-Length": str(len(self.body))}
        failures = [Response(b"", status=204), Response(self.body, status=302),
            Response(self.body, url="https://example.invalid/"),
            Response(self.body, headers=list(good.items()) + [("Content-Length", str(len(self.body)))]),
            Response(self.body, headers=list(good.items()) + [("Content-Encoding", "gzip")]),
            Response(self.body, headers=list(good.items()) + [("Transfer-Encoding", "chunked")]),
            Response(self.body[:-1], headers=list(good.items())),
            Response(self.body + b"x", headers=list(good.items())),
            Response(b"{"), Response(b'{"workflow_run_id":1,"workflow_run_id":2}'),
            Response(json.dumps(self.data | {"extra": True}).encode()),
            Response(json.dumps(self.data | {"workflow_run_id": True}).encode()),
            Response(json.dumps(self.data | {"workflow_run_id": int(contract.OLD_RUN)}).encode()),
            Response(json.dumps(self.data | {"run_url": "https://example.invalid"}).encode()),
            Response(json.dumps(self.data | {"html_url": self.data["html_url"] + "?x=1"}).encode()),
        ]
        for index, bad in enumerate(failures):
            with self.subTest(index=index), self.assertRaises((ValueError, UnicodeError)):
                dispatch._receipt(bad, self.raw)
        self.assertNotIn(self.companion, self.db.rows)
        self.assertEqual(self.posts, [])
        self.key_loader.assert_not_called()

    def test_lost_dispatch_stays_claimed_no_callback_or_retry(self):
        self.assertFalse(self.send(OSError("synthetic unknown dispatch result")))
        self.assertEqual(self.db.rows[self.companion].fields["phase"], "claimed")
        self.assertFalse(self.callback())
        self.assertFalse(self.send(Response(self.body)))
        self.assertEqual(len(self.posts), 2)

    def test_204_after_dispatch_stays_claimed_no_retry(self):
        self.assertFalse(self.send(Response(b"", status=204)))
        self.assertEqual(self.db.rows[self.companion].fields["phase"], "claimed")
        self.assertFalse(self.send(Response(self.body)))
        self.assertEqual(len(self.posts), 2)

    def test_lost_response_exit_stays_claimed_no_retry(self):
        self.assertFalse(self.send(Response(self.body, lost=True)))
        self.assertEqual(self.db.rows[self.companion].fields["phase"], "claimed")
        self.assertFalse(self.callback())
        self.assertFalse(self.send(Response(self.body)))
        self.assertEqual(len(self.posts), 2)


if __name__ == "__main__":
    unittest.main()
