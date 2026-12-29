"""Synthetic fixture: transport uses no network or actual key."""
import io
import json
import unittest
from report_notification_contract import PrivateModerationScope, DeliveryState, installation_request, issue_payload
from report_private_transport import PrivateReportTransport

SCOPE = PrivateModerationScope(123, 456, "fixture-owner", "fixture-private")
REF = "a"*32
TOKEN = "ghs_fixture_fixture_fixture"
PAYLOAD = issue_payload(SCOPE, REF, DeliveryState.RESERVED)
ISSUE = {**PAYLOAD, "number": 42, "repository_url": SCOPE.repository_url,
         "html_url": "https://github.com/fixture-owner/fixture-private/issues/42",
         "assignees": [{"login": SCOPE.owner}]}
INSTALL = {"token": TOKEN, "permissions": {"issues": "write"},
    "repositories": [{"id": 456, "full_name": SCOPE.full_name, "private": True}]}


class Response(io.BytesIO):
    def __init__(self, url, status, data, headers=None):
        super().__init__(json.dumps(data).encode("ascii") if type(data) is not bytes else data)
        self.url, self.status = url, status
        self.headers = {"Content-Type":"application/json", **(headers or {})}
    def geturl(self):
        return self.url


class TestPrivateTransport(unittest.TestCase):
    def make(self, cases):
        calls = []
        def open_request(req, timeout):
            calls.append((req.full_url, req.get_method(), req.data, req.headers, timeout))
            item = cases.pop(0)
            if isinstance(item, BaseException):
                raise item
            return Response(*item)
        t = PrivateReportTransport(789, SCOPE, lambda: b"fixture-key", opener=open_request,
            signer=lambda *args, **kwargs: "fixture.jwt.signature")
        return t, calls

    def install_url(self):
        return "https://api.github.com/app/installations/123/access_tokens"

    def test_exact_send_and_independent_get(self):
        t,c = self.make([(self.install_url(), 201, INSTALL), (SCOPE.issues_url, 201, ISSUE),
                         (SCOPE.issues_url+"/42", 200, ISSUE)])
        self.assertEqual(t.acquire_token(123, installation_request(SCOPE)), INSTALL)
        self.assertEqual(t.post_issue(SCOPE.issues_url,TOKEN,PAYLOAD), ISSUE)
        self.assertEqual(t.read_issue(SCOPE.issues_url+"/42",TOKEN), ISSUE)
        self.assertEqual([x[1] for x in c], ["POST","POST","GET"])
        self.assertEqual(json.loads(c[0][2]), installation_request(SCOPE))
        self.assertEqual(json.loads(c[1][2]), PAYLOAD)
        self.assertEqual(c[2][2],None)
        self.assertEqual([x[-1] for x in c],[5,5,5])

    def test_reject_broader_and_wrong_scope(self):
        for changed in [{"permissions":{"issues":"write","contents":"write"}},
                        {"repositories":[{"id":456,"full_name":SCOPE.full_name,"private":False}]}]:
            t,c = self.make([(self.install_url(),201,{**INSTALL,**changed})])
            with self.assertRaises(ValueError): t.acquire_token(123,installation_request(SCOPE))
            self.assertEqual(len(c),1)
        t,c = self.make([])
        for f in (lambda:t.acquire_token(124, installation_request(SCOPE)),
                  lambda:t.post_issue("https://example.invalid/issues",TOKEN,PAYLOAD),
                  lambda:t.post_issue(SCOPE.issues_url,TOKEN,{**PAYLOAD,"title":"private content"}),
                  lambda:t.read_issue(SCOPE.issues_url+"/42?secret=1",TOKEN)):
            with self.assertRaises(ValueError): f()
        self.assertEqual(c,[])

    def test_failure_never_retry(self):
        for case in [OSError(), ("https://example.invalid",201,ISSUE),
                     (SCOPE.issues_url,302,ISSUE), (SCOPE.issues_url,201,b"x"*262145),
                     (SCOPE.issues_url,201,b'{"x":1,"x":2}')]:
            t,c=self.make([case])
            with self.assertRaises((ValueError,OSError)): t.post_issue(SCOPE.issues_url,TOKEN,PAYLOAD)
            self.assertEqual(len(c),1)

    def test_reconcile_bounded_and_no_repost(self):
        u=SCOPE.issues_url+"?state=all&per_page=100&page="
        t,c=self.make([(u+"1",200,[ISSUE])])
        self.assertEqual(t.reconcile_issue(SCOPE.issues_url,TOKEN,REF), {"complete":True,"matches":[ISSUE]})
        self.assertEqual([x[1] for x in c],["GET"])
        t,c=self.make([(u+"1",200,[ISSUE, ISSUE])])
        self.assertEqual(len(t.reconcile_issue(SCOPE.issues_url,TOKEN,REF)["matches"]),2)
        t,c=self.make([(u+str(i),200,[],{"Link":'<https://example.invalid>; rel="next"'}) for i in range(1,4)])
        self.assertFalse(t.reconcile_issue(SCOPE.issues_url,TOKEN,REF)["complete"])
        self.assertEqual([x[0] for x in c],[u+"1",u+"2",u+"3"])

    def test_mismatched_reference_readback_not_candidate(self):
        u=SCOPE.issues_url+"?state=all&per_page=100&page=1"
        t,c=self.make([(u,200,[{**ISSUE,"assignees":[]}])])
        self.assertEqual(t.reconcile_issue(SCOPE.issues_url,TOKEN,REF),{"complete":False,"matches":[]})

if __name__=="__main__": unittest.main()
