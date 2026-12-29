"""Runtime composition fixtures; no secret files, network or ADC."""
import io
import json
import unittest
from unittest.mock import patch
from report_submission_runtime import (
    RUNTIME, ATTESTED, NATIVE_ONLY, HMAC_KEY, REPORTS_KEY, REQUIRED,
    LOCAL_PER_MINUTE, LocalAdmission, configured_report_route,
)
from report_submission_mount import FLAG, PATH, PROJECT
from report_submission import OnePrivateTest
from datetime import datetime, timezone, timedelta
NOW=datetime(2026,12,28,tzinfo=timezone.utc)
PLAN=OnePrivateTest("1"*32,"2"*64,NOW,NOW+timedelta(minutes=10))

ENV = {**RUNTIME, FLAG:"1", ATTESTED:"1", NATIVE_ONLY:"1",
       "POINTIFY_V2_PUBLICATION_API":"1", "GOOGLE_CLOUD_PROJECT":PROJECT,
       **dict(zip(REQUIRED, ("99","123","456","fixture-owner","fixture-private")))}

class TestRuntime(unittest.TestCase):
    def make(self, env=ENV, **kw):
        calls=[]
        class DB:
            prefix = "projects/"+PROJECT+"/databases/(default)/documents"
            def transact(self,*a):
                raise AssertionError("malformed/auth-failed cannot touch database")
        class Transport:
            def __init__(self, app, scope, load_key): calls.append("transport")
            def acquire_token(self,*a): raise AssertionError("no unauthenticated token")
            post_issue=acquire_token
            read_issue=acquire_token
            reconcile_issue=acquire_token
        def load(path, cap):
            calls.append(path)
            if path != HMAC_KEY: raise AssertionError("no PEM read before valid report")
            return b"a"*64
        def db(*a,**k):
            calls.append("db-construction")
            return DB()
        options=dict(preview_enabled=True, db_factory=db, claims=lambda raw:None,
              read_secret=load, make_transport=Transport, local_admission_factory=lambda:lambda:True,
              runtime_attestation=lambda:True, test_plan=PLAN, bounded_body_reader=lambda env,size,deadline:env["wsgi.input"].read(size))
        options.update(kw)
        route=configured_report_route(env,lambda:None,**options)
        return route,calls

    def test_default_off_never_reads_any_dependencies(self):
        for k in (*RUNTIME, FLAG, ATTESTED, NATIVE_ONLY, "POINTIFY_V2_PUBLICATION_API","GOOGLE_CLOUD_PROJECT"):
            route,calls=self.make({**ENV,k:"wrong"})
            self.assertIsNone(route)
            self.assertEqual(calls,[])
        route,calls=self.make(ENV,preview_enabled=False)
        self.assertIsNone(route)
        self.assertEqual(calls,[])

    def test_flags_alone_are_not_runtime_attestation(self):
        for kw in ({"runtime_attestation": None}, {"bounded_body_reader": None}, {"test_plan": None},
                   {"runtime_attestation": lambda: False},
                   {"runtime_attestation": lambda: (_ for _ in ()).throw(OSError())}):
            route, calls = self.make(**kw)
            self.assertIsNone(route)
            self.assertEqual(calls, [])

    def test_local_admission_limit(self):
        now=[120]
        a=LocalAdmission(lambda:now[0])
        self.assertTrue(all(a() for _ in range(LOCAL_PER_MINUTE)))
        self.assertFalse(a())
        now[0]=180
        self.assertTrue(a())
        now[0]=120
        self.assertFalse(a())

    def test_invalid_frames_and_failed_auth_no_database_or_token(self):
        route,calls=self.make()
        self.assertEqual(calls,[HMAC_KEY,"transport","db-construction"])
        raw=b'{"designId":"fixture_design","reason":"spam","action":"submit"}'
        for header in ("invalid","Bearer fixture.jwt.signature"):
            e={"PATH_INFO":PATH,"REQUEST_METHOD":"POST","CONTENT_TYPE":"application/json",
               "CONTENT_LENGTH":str(len(raw)),"HTTP_AUTHORIZATION":header,"wsgi.input":io.BytesIO(raw)}
            status=[]
            body=b"".join(route(e,lambda *a:status.extend(a)))
            self.assertEqual(json.loads(body),{"status":"rejected"})
            self.assertIn(status[0],("400 Bad Request","403 Forbidden"))
            self.assertEqual(e["wsgi.input"].tell(), 0)
        self.assertEqual(calls,[HMAC_KEY,"transport","db-construction"])

    def test_invalid_hmac_config_stays_off(self):
        route,calls=self.make(read_secret=lambda *a:b"not-canonical")
        self.assertIsNone(route)
        self.assertEqual(calls,[])

    def test_exact_router_disabled_and_separate_from_gallery(self):
        from render_wsgi import create_render_wsgi
        def unexpected(*args, **kwargs):
            raise AssertionError("unrelated route must not execute")
        env={"PATH_INFO":PATH,"REQUEST_METHOD":"POST"}
        observed=[]
        start=lambda *a:observed.extend(a)
        off=create_render_wsgi(unexpected,unexpected,gallery=unexpected)
        self.assertEqual(json.loads(b"".join(off(env,start))),{"status":"missing"})
        self.assertEqual(observed[0],"404 Not Found")
        observed.clear()
        def adapter(actual,start_response):
            self.assertIs(actual,env)
            start_response("202 Accepted",[])
            return [b'{"status":"saved_pending"}']
        on=create_render_wsgi(unexpected,unexpected,gallery=unexpected,report_submission=adapter)
        self.assertEqual(json.loads(b"".join(on(env,start))),{"status":"saved_pending"})
        self.assertEqual(observed[0],"202 Accepted")

    def test_router_report_capacity_held_until_iterator_closed(self):
        from render_wsgi import create_render_wsgi
        env={"PATH_INFO":PATH,"REQUEST_METHOD":"POST"}
        def adapter(env, start):
            start("200 OK", [])
            yield b"first"
            yield b"second"
        app=create_render_wsgi(None, report_submission=adapter)
        start=lambda *a: None
        first=app(env,start)
        self.assertEqual(next(first), b"first")
        status=[]
        self.assertEqual(json.loads(b"".join(app(env,lambda *a: status.extend(a)))),{"error":"busy"})
        self.assertEqual(status[0],"503 Service Unavailable")
        first.close()
        self.assertEqual(b"".join(app(env,start)),b"firstsecond")

if __name__=="__main__": unittest.main()
