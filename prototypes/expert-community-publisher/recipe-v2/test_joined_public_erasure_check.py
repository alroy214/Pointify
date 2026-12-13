"""Disposable cross-check of direct public delivery against the actual coordinator."""
import os
import json
import unittest
from hashlib import sha256
from io import BytesIO

from erasure_store import _DEMO_PROJECT
from account_erasure import Phase
from firestore_claim import EmulatorFirestore
from publication_gateway import BASE, make_publication_wsgi
from test_joined_known_scope_erasure_emulator import KnownScopeFixture


def request(app, path):
    calls = []
    response = b"".join(app({"PATH_INFO": BASE + path, "REQUEST_METHOD": "GET",
                            "HTTP_AUTHORIZATION": "", "wsgi.input": BytesIO(b"")},
                           lambda status, headers: calls.append((status, dict(headers)))))
    status, headers = calls[0]
    assert headers["Cache-Control"] == "no-store"
    return int(status.split()[0]), response


def exercise(*, legacy):
    t = KnownScopeFixture("test_actual_coordinator_restores_after_interrupted_mailbox_and_stops_auth")
    t.setUp()
    if legacy:
        t.replace_public_with_legacy_shape()
    port = int(os.environ["FIRESTORE_EMULATOR_HOST"].split(":")[1])
    connectors = [EmulatorFirestore(port, _DEMO_PROJECT), EmulatorFirestore(port, _DEMO_PROJECT)]
    apps = [make_publication_wsgi(connector, lambda _: (_ for _ in ()).throw(RuntimeError("no guest token")))
            for connector in connectors]
    pubid = t.media[-1]
    original = t.get(t.media)[0].fields
    image = b"hashed fixture only"
    assert sha256(image).hexdigest() == original["sha256"]
    t.put(t.media, original | {"payload":image})
    c = ("config","community")
    q = ("config","expertRecipeQueue")
    def configure():
        t.put(c, {"enabled":True,"publicReadEnabled":True})
        t.put(q, {"enabled":True})
    configure()
    for app in apps:
        assert request(app,"public/"+pubid) == (200,image)
        code, response = request(app,"catalog")
        assert code == 200 and [x["id"] for x in json.loads(response)["items"]] == [pubid]
    # The exact #209 closed fixture intentionally rejects all config roots.
    # Remove our two *test-owned* docs for the mutation, then restore exact settings.
    t.db.transact(lambda _:(None,[{"delete":t.db.path(path)} for path in (c,q)]))
    t.store.start_verified(t.identity,confirm=True)
    t.step_to(t.worker(),Phase.VERIFY)
    assert t.get(t.media,("expertV2PublicationCounts",sha256(t.uid.encode()).hexdigest())) == [None,None]
    assert t.get(t.other_vector)[0].fields["rating"] == 1
    assert t.get(("expertV2PublicFeed","recent"))[0].fields == {"ids":[]}
    configure()
    for app in apps:
        assert request(app,"public/"+pubid) == (404,b'{"status":"not_found"}')
        assert request(app,"catalog")[0] == 200
        assert json.loads(request(app,"catalog")[1]) == {"items":[]}
    print("Independent #204 shared kernel:", "reconciled legacy" if legacy else "canonical",
          "direct 200->404, feed 1->0, no-store, owned count absent, neighbor rating decremented.")
if __name__ == "__main__":
    exercise(legacy=False)
    exercise(legacy=True)
