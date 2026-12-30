"""Local synthetic route/pin boundary tests; not a provider or owner read."""
import io
import json
import unittest
from time import time
from unittest.mock import Mock, patch
import triangle_masked_diagnostic as d
import render_wsgi as r

RID="123456789"
SHA="a"*40
ALIAS=d.TRIANGLE_ALIAS

def call(app,route=d.ROUTE,body=d.REQUEST,token="Bearer good"):
    start=Mock()
    env={"PATH_INFO":route,"HTTP_AUTHORIZATION":token,"REQUEST_METHOD":"POST",
         "CONTENT_TYPE":"application/json","CONTENT_LENGTH":str(len(body)),"wsgi.input":io.BytesIO(body)}
    out=app(env,start)
    parsed=json.loads(b"".join(out))  # bounded WSGI generator starts on iteration
    return start.call_args.args[0],parsed

class Integration(unittest.TestCase):
    def setUp(self):
        patcher = patch.object(d, "_fork_ready", return_value=True)
        self.fork = patcher.start()
        self.addCleanup(patcher.stop)

    def test_missing_or_lost_fork_witness_before_any_data_access(self):
        db = Mock()
        app = d.make_triangle_diagnostic(db, object(), enabled=True, reviewed_alias=ALIAS,
                                         reviewed_run_id=RID, reviewed_run_sha=SHA, expires_epoch=int(time())+300)
        with patch.object(d, "_verify", return_value=True) as auth:
            self.fork.return_value = False
            self.assertEqual(call(app)[0], "404 Not Found")
            auth.assert_not_called()
            db.assert_not_called()
            self.fork.side_effect = [True, False]
            self.assertEqual(call(app), ("503 Service Unavailable", d.UNKNOWN))
            auth.assert_called_once()
            db.assert_not_called()
            self.fork.side_effect = None
            self.fork.return_value = True
            self.assertEqual(call(app)[0], "409 Conflict")
            db.assert_not_called()

    def test_default_router_absent(self):
        worker=Mock(side_effect=AssertionError("worker called"))
        app=r.create_render_wsgi(worker)
        self.assertEqual(call(app),("404 Not Found",{"status":"not_found"}))
        worker.assert_not_called()

    def test_route_uses_supplied_exact_delegate(self):
        handler=Mock(return_value=[b'{"status":"synthetic"}'])
        def route(env,start):
            handler()
            start("200 OK",[])
            return [b'{"status":"synthetic"}']
        app=r.create_render_wsgi(Mock(),triangle_diagnostic=route)
        self.assertEqual(call(app),("200 OK",{"status":"synthetic"}))
        handler.assert_called_once()

    def test_expiry_pins_and_duplicate(self):
        db=Mock()
        auth=Mock(return_value=True)
        good={"schema":1,"status":"verified","attempt":2,"phase":"begun","delivery":"accepted","reviewedPublicPairMatches":True}
        def make(**overrides):
            params=dict(enabled=True, reviewed_alias=ALIAS, reviewed_run_id=RID, reviewed_run_sha=SHA,
                        expires_epoch=int(time())+300)
            return d.make_triangle_diagnostic(db,object(),**(params|overrides))
        with patch.object(d,"_verify",auth),patch.object(d,"_read_snapshot",return_value=good) as snapshot:
            for kwargs in ({"enabled":False},{"reviewed_alias":"wrong"},{"reviewed_run_id":""},
                           {"reviewed_run_sha":"bad"},{"expires_epoch":int(time())-1},
                           {"expires_epoch":int(time())+1000}):
                self.assertEqual(call(make(**kwargs))[0],"404 Not Found")
            db.assert_not_called(); auth.assert_not_called()
            app=make()
            auth.return_value=False
            self.assertEqual(call(app)[0],"403 Forbidden")
            db.assert_not_called()
            auth.return_value=True
            self.assertEqual(call(app,body=b"{}")[0],"400 Bad Request")
            db.assert_not_called()
            self.assertEqual(call(app),("200 OK",good))
            self.assertEqual(auth.call_args.kwargs["required"],
                             d.CLAIMS|{"actor_id":d.OWNER_ID,"run_id":RID,"sha":SHA,"run_attempt":"1"})
            self.assertEqual(call(app)[0],"409 Conflict")
            snapshot.assert_called_once(); db.assert_called_once()

    def test_unknown_consumes_but_no_retry(self):
        db=Mock()
        app=d.make_triangle_diagnostic(db,object(),enabled=True,reviewed_alias=ALIAS,reviewed_run_id=RID,
                                       reviewed_run_sha=SHA,expires_epoch=int(time())+300)
        with patch.object(d,"_verify",return_value=True),patch.object(d,"_read_snapshot",side_effect=ValueError("no proof")):
            self.assertEqual(call(app),("503 Service Unavailable",d.UNKNOWN))
            self.assertEqual(call(app)[0],"409 Conflict")
            db.assert_called_once()
