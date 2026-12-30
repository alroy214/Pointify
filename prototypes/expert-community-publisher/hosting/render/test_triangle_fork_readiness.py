import os
import runpy
from pathlib import Path
import unittest
from types import SimpleNamespace
from unittest.mock import patch
import triangle_fork_readiness as r

class ForkReadiness(unittest.TestCase):
    def setUp(self):
        self.commit = "a" * 40
        patcher = patch.dict(os.environ, {
            "RENDER":"true", "RENDER_SERVICE_ID":r._SERVICE,
            "GOOGLE_CLOUD_PROJECT":r._PROJECT, "RENDER_GIT_COMMIT":self.commit,
        }, clear=True)
        patcher.start(); self.addCleanup(patcher.stop)
        self.addCleanup(setattr,r,"_witness",None)
        r._witness = None
        p = patch.object(r.os, "getpid", return_value=12)
        p.start(); self.addCleanup(p.stop)
        p = patch.object(r.os, "getppid", return_value=11)
        p.start(); self.addCleanup(p.stop)
        app = lambda: None
        app.pointify_app_created_pid = 12
        self.worker = SimpleNamespace(pid=12, pointify_fork_witness=(12,11),
                                      cfg=SimpleNamespace(workers=1,preload_app=False), wsgi=app)

    def test_actual_no_preload_post_fork_and_exact_commit(self):
        self.assertFalse(r.ready())
        self.assertEqual(r.record_initialized(self.worker), ("ready", self.commit))
        self.assertTrue(r.ready())
        os.environ["RENDER_GIT_COMMIT"] = "b"*40
        self.assertFalse(r.ready())

    def test_wrong_worker_master_count_preload_parent_or_factory(self):
        w=self.worker
        for obj,name,new in ((w,"pid",13),(w,"pointify_fork_witness",(12,10)),
            (w.cfg,"workers",2),(w.cfg,"preload_app",True),(w.cfg,"preload_app",None),
            (w.wsgi,"pointify_app_created_pid",11)):
            with patch.object(obj,name,new):
                self.assertEqual(r.record_initialized(w), ("not_ready",self.commit))
                self.assertFalse(r.ready())
        r.record_initialized(w)
        with patch.object(r.os,"getppid",return_value=13):
            self.assertFalse(r.ready())

    def test_scope_and_malformed_commit_fail(self):
        for name,new in (("RENDER","false"),("RENDER_SERVICE_ID","wrong"),
                         ("GOOGLE_CLOUD_PROJECT","wrong"),("RENDER_GIT_COMMIT","bad"),
                         ("FIRESTORE_EMULATOR_HOST","localhost"),("FIREBASE_AUTH_EMULATOR_HOST","localhost")):
            with patch.dict(os.environ,{name:new}):
                self.assertEqual(r.record_initialized(self.worker),("not_ready","unavailable"))
                self.assertFalse(r.ready())

    def test_exact_gunicorn_hooks_dormant_and_master_count(self):
        with patch.dict(os.environ, {"PORT":"8080"}):
            config = runpy.run_path(str(Path(__file__).with_name("render-gunicorn.conf.py")))
        for count,expected in ((2,False),(1,True)):
            w = self.worker
            del w.pointify_fork_witness
            config["post_fork"](SimpleNamespace(pid=11,num_workers=count),w)
            with self.assertLogs("gunicorn.error",level="INFO") as logs:
                config["post_worker_init"](w)
            self.assertEqual(r.ready(),expected)
            phase = "ready" if expected else "not_ready"
            self.assertEqual(logs.output,[f"INFO:gunicorn.error:[pointify-triangle-fork] {phase} commit={self.commit}"])
            if count==2:
                # Prepare the fixture attribute for the next iteration only.
                w.pointify_fork_witness=(12,11)
