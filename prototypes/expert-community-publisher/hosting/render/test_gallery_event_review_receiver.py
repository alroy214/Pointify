"""Network-free integrated current event → signed request → exact stage → ordinary PR."""
from dataclasses import replace
from base64 import b64encode
from hashlib import sha1, sha256
from io import BytesIO, StringIO
from contextlib import redirect_stdout
import json
from time import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import jwt
from cryptography.hazmat.primitives.asymmetric import rsa

import gallery_event_review_receiver as receiver
from render_wsgi import create_render_wsgi, CURRENT_REGULAR_REVIEW
from gallery_event_app_sender import ACTOR_ID, INSTALL, REPO_ID, REPOSITORY
from gallery_event_review_transport import PULLS, create_normal_review
from regular_event_runtime import _result
from regular_event_v2_adapter import PublicLocator, EventEnvelope, RegularEvent
from regular_gallery_github_read import ISSUER


class CurrentReviewTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key=rsa.generate_private_key(public_exponent=65537,key_size=2048)

    def setUp(self):
        self.calls=[]
        self.source,self.head,self.alias,self.pub="a"*40,"b"*40,"c"*32,"d"*32
        self.locator=PublicLocator(self.alias,self.pub)
        self.stem="cursor-"+"e"*64
        self.title,self.display="Mint Arrow","lunar_otter_1234"
        self.png,self.profile=b"synthetic png",b"synthetic profile"
        meta={"kind":"vector","stem":self.stem,"title":self.title,"namePolicy":"regular-color-shape-v1",
              "creatorAlias":self.alias,"creatorName":"@"+self.display,"publicationId":self.pub,"publishedAt":"2026-01-01T00:00:00.000000000Z"}
        hash_json=lambda value:sha256(receiver.canonical(value).encode("ascii")).hexdigest()
        commitment=hash_json({"domain":"pointify-gallery-content-v2","kind":"regular","png":sha256(self.png).hexdigest(),
                             "recipeOrProfile":sha256(self.profile).hexdigest(),"publicMetadata":hash_json(meta)})
        envelope=EventEnvelope("regular",self.locator.wake(),1,"f"*64,"current",commitment)
        event=RegularEvent(self.locator,envelope,meta,self.png,self.profile)
        raw=event.dispatch_inputs()["event"]
        self.wire=json.loads(raw)
        self.receipt=_result(event)
        self.value={"wire":self.wire,"source":self.source,"commit":self.head,"runId":"123"}
        self.branch="automation/community-typed-event-"+self.source+"-"+self.locator.wake()
        self.handle="creator_"+self.alias
        self.creator=receiver.LIBRARY+"/creators/"+self.handle+"/README.md"
        self.detail=receiver.LIBRARY+"/cursors/"+self.stem+".md"
        self.old={receiver.INDEX:"# Gallery\n\n## Regular\n\nNo cursors listed in this category yet.\n\n## Expert\n\nOld Expert unchanged.\n",
                  receiver.LEDGER:receiver.canonical({"schema":1,"release":10,"assets":[]})+"\n"}
        self.assets_rows=[{"name":self.stem+suffix,"id":i,"size":len(blob),"sha256":sha256(blob).hexdigest()}
                          for suffix,i,blob in ((".png",11,self.png),(".pointify",12,self.profile))]
        url=receiver.ASSET_URL
        def card(prefix,owner):
            path=prefix+"cursors/"+self.stem+".md"
            return f'| **[Mint Arrow]({path})** |\n| :---: |\n| <a href="{path}"><img src="{url}{self.stem}.png" alt="Mint Arrow cursor" width="47" height="47"></a> |\n| {owner} |\n| [Download]({url}{self.stem}.pointify) |'
        self.new={receiver.INDEX:"# Gallery\n\n## Regular\n\n"+card("",f"[{self.display}](creators/{self.handle}/)")+"\n\n## Expert\n\nOld Expert unchanged.\n",
            self.creator:f"# {self.display}\n\n[Back to the full gallery](../../README.md)\n\n## Regular\n\n"+card("../../",chr(96)+self.handle+chr(96))+"\n\n## Expert\n\nNo cursors listed in this category yet.\n",
            self.detail:f'# Mint Arrow\n\nType: Regular\n\n[{self.display}](../creators/{self.handle}/)\n\n<a href="{url}{self.stem}.png"><img src="{url}{self.stem}.png" alt="Mint Arrow cursor" width="260"></a>\n\n[**Download image**]({url}{self.stem}.png) · [**Download cursor profile**]({url}{self.stem}.pointify)\n\n[Back to the cursor library](../README.md)\n',
            receiver.EVENTS:receiver.canonical({"schema":1,"events":{self.locator.wake():{"wire":self.wire,"stem":self.stem,"pngSha256":sha256(self.png).hexdigest(),"profileSha256":sha256(self.profile).hexdigest(),"creatorPath":self.creator}}})+"\n",
            receiver.LEDGER:receiver.canonical({"schema":1,"release":10,"assets":self.assets_rows})+"\n"}
        self.jwks=SimpleNamespace(get_signing_key=lambda supplied:SimpleNamespace(key=self.key.public_key()))
        self.main=self.source
        self.native_calls=0

    def ref(self,branch):
        return self.main if branch=="main" else self.head

    def file(self,ref,path,missing=False):
        value=(self.old if ref==self.source else self.new).get(path)
        if value is None:
            if missing:
                return None
            raise ValueError("missing")
        return sha1(value.encode("utf-8")).hexdigest(),value

    def commit(self,commit):
        return {"sha":self.head,"parents":[{"sha":self.source}],"files":[{"filename":path,"sha":self.file(commit,path)[0],"status":"modified" if path in self.old else "added"} for path in self.new]}

    def assets(self,release):
        if release!=10:
            raise ValueError("release")
        return [r|{"digest":"sha256:"+r["sha256"]} for r in self.assets_rows]

    def native(self,raw):
        self.native_calls+=1
        if json.loads(raw)!=self.wire:
            raise ValueError("wire")
        return self.receipt

    def transport(self,request,timeout):
        data=json.loads(request.data) if request.data else None
        self.calls.append((request.get_method(),request.full_url,data))
        if request.full_url==INSTALL:
            code,value=201,{"token":"ghs_"+"g"*32,"permissions":{"pull_requests":"write","metadata":"read"},"repositories":[{"id":REPO_ID,"full_name":REPOSITORY}]}
        elif request.get_method()=="GET":
            code,value=200,[]
        else:
            code,value=201,{"number":42,"state":"open","draft":False,"user":{"id":int(ACTOR_ID)},"head":{"repo":{"id":REPO_ID},"ref":self.branch,"sha":self.head},"base":{"repo":{"id":REPO_ID},"ref":"main","sha":self.source}}
        response=BytesIO(json.dumps(value).encode("ascii"))
        response.status=code
        response.geturl=lambda:request.full_url
        return response

    def request(self, *, override=None, enabled=True, mounted=True, record=None, authorize=None):
        now=int(time())
        claims=receiver._claims(self.value)|{"iss":ISSUER,"aud":receiver.EVENT_WRITER_AUDIENCE,"iat":now-1,"nbf":now-1,"exp":now+300}|(override or {})
        token=jwt.encode(claims,self.key,algorithm="RS256",headers={"kid":"fixture-key"})
        raw=receiver.canonical(self.value).encode("ascii")
        env={"PATH_INFO":receiver.ROUTE,"REQUEST_METHOD":"POST","CONTENT_TYPE":"application/json","CONTENT_LENGTH":str(len(raw)),"wsgi.input":BytesIO(raw),"HTTP_AUTHORIZATION":"Bearer "+token}
        def create(observe,*,enabled=False):
            return create_normal_review(observe,enabled=enabled,open_request=self.transport,load_key=lambda:b"fake",sign=lambda *a,**kw:"assertion")
        app=receiver.make_current_review_receiver(lambda:None,self.jwks,enabled=enabled,github=self,native=self.native,create=create,
            authorize_review=authorize or (lambda *args: True),
            **({"record":record} if record is not None else {}))
        self.assertEqual(CURRENT_REGULAR_REVIEW, receiver.ROUTE)
        router=create_render_wsgi(lambda *_: self.fail("wrong route"),
            gallery=lambda *_: self.fail("generic gallery fallback"),
            current_regular_review=app if mounted else None)
        status=[]
        body=b"".join(router(env,lambda s,h:status.append(s)))
        return status[0],json.loads(body)

    def get(self,path,*,missing=False):
        if path == "/git/ref/heads/" + self.branch and missing:
            return {"present":True} if getattr(self,"branch_exists",False) else None
        raise AssertionError("unexpected exact read")

    def begin_historical_actions(self, raw, source):
        self.assertEqual(sha256(raw.encode("ascii")).hexdigest(), receiver.HISTORICAL_WIRE_SHA256)
        self.assertEqual(source, self.source)

    def require_remaining(self, minimum):
        self.assertEqual(minimum, receiver.HISTORICAL_REMAINING_CORE_READS)
        self.rate_checks = getattr(self, "rate_checks", []) + [minimum]
        receiver.need(type(getattr(self, "rate_remaining", 60)) is int
                      and getattr(self, "rate_remaining", 60) >= minimum)

    def test_public_reader_caches_only_exact_immutable_commit_and_path(self):
        seen = []
        budget = 60
        rate_status = "valid"
        immutable = "1"*40
        blob = b"synthetic immutable content"
        blob_sha = sha1(b"blob " + str(len(blob)).encode("ascii") + b"\0" + blob).hexdigest()
        def fake(request, timeout):
            nonlocal budget
            path = request.full_url[len(receiver.REPO):]
            seen.append(path)
            budget -= 1
            headers = ({"X-RateLimit-Resource":"core", "X-RateLimit-Limit":"60",
                        "X-RateLimit-Remaining":str(budget)} if rate_status == "valid" else
                       {"X-RateLimit-Resource":"core", "X-RateLimit-Limit":"60",
                        "X-RateLimit-Remaining":"invalid"} if rate_status == "malformed" else {})
            if path.startswith("/contents/docs/missing.md?ref="):
                raise receiver.HTTPError(request.full_url, 404, "missing", headers, BytesIO())
            if path.startswith("/contents/docs/example.md?ref="):
                value = {"type":"file", "path":"docs/example.md", "encoding":"base64",
                         "size":len(blob), "sha":blob_sha, "content":b64encode(blob).decode("ascii")}
            elif path == "/commits/" + immutable + "?per_page=100":
                value = {"sha":immutable,"files":[{"filename":"docs/example.md"}]}
            elif path == "/git/ref/heads/main":
                value = {"ref":"refs/heads/main", "object":{"type":"commit","sha":str(seen.count(path))*40}}
            elif path == "/releases/tags/community-cursor-library":
                value = {"id":10,"tag_name":"community-cursor-library","draft":False}
            elif path == "/releases/10/assets?per_page=100":
                value = [{"id":seen.count(path)}]
            elif path.startswith("/actions/runs/"):
                value = {"observed":seen.count(path)}
            else:
                raise AssertionError("unexpected public read " + path)
            reply = BytesIO(json.dumps(value).encode("ascii"))
            reply.status, reply.headers = 200, headers
            reply.geturl = lambda: request.full_url
            return reply
        reader = receiver.PublicGithub(request=fake)
        self.assertEqual(reader.file(immutable,"docs/example.md"),(blob_sha,blob.decode()))
        self.assertEqual(reader.file(immutable,"docs/example.md"),(blob_sha,blob.decode()))
        self.assertEqual(seen.count("/contents/docs/example.md?ref="+immutable),1)
        for _ in range(2):
            reader.file("main","docs/example.md")  # mutable ref, no cache
            self.assertIsNone(reader.file(immutable,"docs/missing.md",missing=True))
        self.assertEqual(seen.count("/contents/docs/example.md?ref=main"),2)
        self.assertEqual(seen.count("/contents/docs/missing.md?ref="+immutable),1)
        with self.assertRaises(ValueError):
            reader.file(immutable,"docs/missing.md")  # absence not a required file
        first = reader.commit(immutable)
        first["files"].clear()  # caller can't mutate the trusted cache
        self.assertEqual(len(reader.commit(immutable)["files"]),1)
        self.assertEqual(seen.count("/commits/"+immutable+"?per_page=100"),1)
        another = receiver.PublicGithub(request=fake)
        another.file(immutable,"docs/example.md")
        self.assertEqual(seen.count("/contents/docs/example.md?ref="+immutable),2)
        self.assertNotEqual(reader.ref("main"),reader.ref("main"))
        self.assertNotEqual(reader.assets(10),reader.assets(10))
        # Arbitrary Actions reads are never admitted or authenticated.
        with self.assertRaises(ValueError):
            reader.get("/actions/runs/123")
        self.assertEqual(reader.remaining,budget)
        reader.require_remaining(budget)
        with self.assertRaises(ValueError):
            reader.require_remaining(budget+1)
        for invalid in ("missing","malformed"):
            rate_status = invalid
            reader.ref("main")  # actual mutable GET must replace stale budget
            self.assertIsNone(reader.remaining)
            with self.assertRaises(ValueError):
                reader.require_remaining(1)

    def test_historical_actions_read_is_exact_scoped_fresh_and_no_credential_leak(self):
        raw = receiver.canonical(self.wire)
        pin = sha256(raw.encode("ascii")).hexdigest()
        env = receiver.SCOPE | {"POINTIFY_RENDER_GALLERY_HISTORICAL_CURRENT_DIAGNOSTIC_SOURCE": self.source}
        token = "ghs_" + "R" * 40
        old = "/actions/runs/" + receiver.HISTORICAL_RUN_ID
        jobs = old + "/attempts/1/jobs?per_page=100"
        seen = []
        permissions = {"actions":"read", "metadata":"read"}
        repo_id = REPO_ID
        action_remaining = "99"
        deny = False
        def fake(request, timeout):
            seen.append((request.full_url, request.get_method(), request.get_header("Authorization")))
            if request.full_url == INSTALL:
                self.assertEqual(request.get_method(), "POST")
                self.assertEqual(json.loads(request.data), {"repository_ids":[REPO_ID], "permissions":{"actions":"read"}})
                self.assertEqual(request.get_header("Authorization"), "Bearer synthetic-app-assertion")
                value = {"token":token, "permissions":permissions, "repositories":[{"id":repo_id,"full_name":REPOSITORY}]}
                status = 201
            elif request.full_url in (receiver.REPO + old, receiver.REPO + jobs):
                self.assertEqual(request.get_method(), "GET")
                self.assertEqual(request.get_header("Authorization"), "Bearer " + token)
                if deny:
                    raise receiver.HTTPError(request.full_url, 403, "secret raw reason", {
                        "X-RateLimit-Resource":"core", "X-RateLimit-Limit":"5000", "X-RateLimit-Remaining":"0",
                        "X-RateLimit-Reset":"1030", "Retry-After":"12"}, BytesIO())
                status, value = 200, {"observed":len(seen)}
            else:
                self.assertEqual(request.full_url, receiver.REPO + "/git/ref/heads/main")
                self.assertIsNone(request.get_header("Authorization"))
                status, value = 200, {"ref":"refs/heads/main", "object":{"type":"commit","sha":self.source}}
            reply = BytesIO(json.dumps(value).encode("ascii"))
            reply.status = status
            reply.headers = {"X-RateLimit-Resource":"core", "X-RateLimit-Limit":"5000", "X-RateLimit-Remaining":action_remaining if "actions/runs" in request.full_url else "59"}
            reply.geturl = lambda: request.full_url
            return reply
        make = lambda e: receiver.PublicGithub(request=fake, historical_env=e, load_key=lambda:b"synthetic-key", clock=lambda:1000)
        with patch.object(receiver, "HISTORICAL_WIRE_SHA256", pin), patch.object(receiver.jwt, "encode", return_value="synthetic-app-assertion"):
            reader = make(env)
            with self.assertRaises(ValueError): reader.get(old)
            with self.assertRaises(ValueError): reader.begin_historical_actions(raw + " ", self.source)
            for bad in ({}, env | {"RENDER_SERVICE_ID":"wrong"}, env | {"POINTIFY_RENDER_GALLERY_HISTORICAL_CURRENT_DIAGNOSTIC_SOURCE":"f"*40}):
                with self.assertRaises(ValueError): make(bad).begin_historical_actions(raw, self.source)
            self.assertEqual(seen, [])
            reader.begin_historical_actions(raw,self.source)
            for path in ("/actions/runs/1", old + "/attempts/2/jobs?per_page=100", old + "?x=1"):
                with self.assertRaises(ValueError): reader.get(path)
            self.assertEqual(seen, [])
            self.assertNotEqual(reader.get(old),reader.get(old))
            self.assertNotEqual(reader.get(jobs),reader.get(jobs))
            self.assertEqual(sum(row[0] == INSTALL for row in seen),1)
            self.assertEqual(reader.actions_remaining,99)
            self.assertIsNone(reader.remaining)
            reader.ref("main")
            self.assertEqual(reader.remaining,59)
            self.assertEqual(reader.actions_remaining,99)
            reader.require_remaining(36)
            action_remaining = "1"
            reader.get(jobs)
            with self.assertRaises(ValueError): reader.require_remaining(36)
            self.assertEqual(reader.remaining,59)
            action_remaining = "invalid"
            reader.get(jobs)
            self.assertIsNone(reader.actions_remaining)
            with self.assertRaises(ValueError): reader.require_remaining(36)
            deny = True
            output = StringIO()
            with redirect_stdout(output), self.assertRaises(receiver.HTTPError): reader.get(old)
            self.assertIn("lane=actions http=403 remaining=0 reset=minute retryAfter=12",output.getvalue())
            self.assertNotIn(token,output.getvalue()); self.assertNotIn("secret raw reason",output.getvalue())
            self.assertEqual(reader.remaining,59)
            deny = False
            for perms, ident in (({"actions":"write"},REPO_ID), ({"actions":"read","contents":"read"},REPO_ID), ({"actions":"read"},0)):
                permissions, repo_id = perms, ident
                fresh = make(env); fresh.begin_historical_actions(raw,self.source)
                before = len(seen)
                with self.assertRaises(ValueError): fresh.get(old)
                self.assertEqual(len(seen),before+1)
                self.assertEqual(seen[-1][0],INSTALL)

    def test_signed_disposition_only_and_independent_absence(self):
        self.value={"wire":self.wire,"source":self.source,"runId":"123","phase":"begun"}
        seen=[]
        def record(db,raw,source,run_id,phase):
            self.assertEqual(json.loads(raw),self.wire)
            self.assertEqual((source,run_id),(self.source,"123"))
            seen.append(phase)
            return True
        self.assertEqual(self.request(record=record),("200 OK",{"status":"recorded"}))
        self.assertEqual(self.request(override={"run_id":"124"},record=record)[0],"403 Forbidden")
        self.value["phase"]="mutation_started"
        self.assertEqual(self.request(record=record),("200 OK",{"status":"recorded"}))
        self.value["phase"]="prewrite_failed"
        self.assertEqual(self.request(record=record)[0],"503 Service Unavailable")  # pair already exists
        self.assertEqual(seen,["begun","mutation_started"])
        self.assets_rows=[]
        self.branch_exists=True
        self.assertEqual(self.request(record=record)[0],"503 Service Unavailable")
        self.branch_exists=False
        self.assertEqual(self.request(record=record),("200 OK",{"status":"recorded"}))
        self.assertEqual(seen,["begun","mutation_started","prewrite_failed"])
        self.assertEqual(self.calls,[])  # no PR token mint or GitHub mutation
        self.value["phase"]="staged"
        self.assertEqual(self.request(record=record)[0],"400 Bad Request")

    def test_historical_proof_exact_terminal_run_and_no_public_mutation(self):
        raw = receiver.canonical(self.wire)
        pin = sha256(raw.encode("ascii")).hexdigest()
        old_path = "/actions/runs/" + receiver.HISTORICAL_RUN_ID
        old_branch = "automation/community-typed-event-" + receiver.HISTORICAL_SOURCE + "-" + self.locator.wake()
        run = {"id":int(receiver.HISTORICAL_RUN_ID), "run_number":6, "run_attempt":1,
               "event":"workflow_dispatch", "status":"completed", "conclusion":"failure",
               "head_branch":"main", "head_sha":receiver.HISTORICAL_SOURCE,
               "path":".github/workflows/community-cursor-library-event.yml",
               "actor":{"id":int(ACTOR_ID), "login":"pointify-gallery-events[bot]"},
               "triggering_actor":{"id":int(ACTOR_ID)}, "repository":{"id":REPO_ID},
               "head_repository":{"id":REPO_ID}}
        jobs = [{"id":1,"run_id":int(receiver.HISTORICAL_RUN_ID),"status":"completed",
                 "conclusion":"failure","name":"stage-and-review-current-regular"}]
        original_get = self.get
        old_exists = False
        def historical_get(path, *, missing=False):
            if path == old_path:
                return run
            if path == old_path + "/attempts/1/jobs?per_page=100":
                return {"total_count":len(jobs), "jobs":jobs}
            if path == "/git/ref/heads/" + old_branch and missing:
                return {"present":True} if old_exists else None
            return original_get(path, missing=missing)
        with patch.object(receiver, "HISTORICAL_WIRE_SHA256", pin), patch.object(self, "get", side_effect=historical_get):
            # Exact public absence is mandatory even when the historical run failed.
            with self.assertRaises(ValueError):
                receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
            self.assets_rows = []
            # Missing or insufficient actual public budget must fail before
            # returning a post-claim fence (hence before any durable claim).
            for unavailable in (None, receiver.HISTORICAL_REMAINING_CORE_READS - 1):
                self.rate_remaining = unavailable
                with self.assertRaises(ValueError):
                    receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
            self.rate_remaining = receiver.HISTORICAL_REMAINING_CORE_READS
            postcheck = receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
            self.assertEqual(len(self.rate_checks), 3)
            # Post-claim check re-reads exact old terminal and current/old refs,
            # not the already double-attested release inventory or content.
            native_reads = self.native_calls
            with (patch.object(self, "file", side_effect=AssertionError("unexpected second inventory")),
                  patch.object(self, "assets", side_effect=AssertionError("unexpected second release read"))):
                self.assertTrue(postcheck())
            self.assertEqual(self.native_calls, native_reads)
            old_exists = True
            with self.assertRaises(ValueError):
                postcheck()
            with self.assertRaises(ValueError):
                receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
            old_exists = False
            self.branch_exists = True
            with self.assertRaises(ValueError):
                postcheck()
            with self.assertRaises(ValueError):
                receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
            self.branch_exists = False
            for field, bad in (("run_attempt",2),("status","in_progress"),("conclusion","success"),
                               ("head_sha","d"*40),("actor",{"id":0,"login":"not-bot"})):
                with self.subTest(field=field):
                    original = run[field]; run[field] = bad
                    with self.assertRaises(ValueError):
                        receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
                    run[field] = original
            jobs[0]["status"] = "in_progress"
            with self.assertRaises(ValueError):
                receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
            jobs[0]["status"] = "completed"
            self.main = "d"*40
            with self.assertRaises(ValueError):
                postcheck()
            with self.assertRaises(ValueError):
                receiver.prove_historical_prewrite_absence(raw, self.source, self.native, self)
            self.main = self.source
            with self.assertRaises(ValueError):
                receiver.prove_historical_prewrite_absence(raw + " ", self.source, self.native, self)
        self.assertEqual(self.calls, [])  # no token mint, PR or asset mutation

    def test_normal_review_does_not_mint_until_exact_review_grant(self):
        seen = []
        def deny(db, raw, source, run_id):
            seen.append((json.loads(raw), source, run_id))
            return False
        self.assertEqual(self.request(authorize=deny)[0], "503 Service Unavailable")
        self.assertEqual(seen, [(self.wire, self.source, "123")])
        self.assertEqual(self.calls, [])
        self.assertEqual(self.native_calls, 0)

    def test_exact_signed_event_to_normal_pr(self):
        self.assertEqual(self.request(),("200 OK",{"status":"review_created","number":42}))
        self.assertEqual(len(self.calls),3)
        self.assertEqual(self.calls[2][0:2],("POST",PULLS))
        self.assertEqual(self.calls[2][2]["head"],self.branch)
        self.assertGreaterEqual(self.native_calls,6)

    def test_wrong_run_and_default_off_never_read_or_write(self):
        self.assertEqual(self.request(override={"run_id":"124"})[0],"403 Forbidden")
        self.assertEqual(self.request(override={"sha":"f"*40})[0],"403 Forbidden")
        self.assertEqual(self.request(enabled=False)[0],"404 Not Found")
        self.assertEqual(self.request(mounted=False)[0],"404 Not Found")
        self.assertEqual(self.calls,[])
        self.assertEqual(self.native_calls,0)

    def test_stale_source_or_tampered_content_never_mints(self):
        self.main="a"*39+"b"
        self.assertEqual(self.request()[0],"503 Service Unavailable")
        self.main=self.source
        self.new[receiver.INDEX]+="unexpected\n"
        self.assertEqual(self.request()[0],"503 Service Unavailable")
        self.assertEqual(self.calls,[])

if __name__=="__main__":
    unittest.main()
