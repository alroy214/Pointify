"""Actual V1/V2 guest WSGI over localhost and the joined disposable deletion worker."""
from contextlib import contextmanager
from hashlib import sha256
from datetime import datetime,timezone
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
from PIL import Image
from urllib.error import HTTPError
from urllib.request import Request,urlopen
from wsgiref.simple_server import WSGIRequestHandler,make_server

from account_erasure import Phase
from durable_publisher import DurableExpertPublisher,stamp
from erasure_store import _DEMO_PROJECT
from expert_catalog import PublicExpertCatalog
from expert_media_ingest import Principal
from firestore_claim import EmulatorFirestore
from http_gateway import create_gateway
from publication_gateway import make_publication_wsgi
from test_durable_publisher import Renderer,SPEC,render_fixture
from test_joined_known_scope_erasure_emulator import KnownScopeFixture


def _no_identity(_):
    raise AssertionError("guest request must not verify an Auth token")


class Quiet(WSGIRequestHandler):
    def log_message(self,*_):
        pass


@contextmanager
def guest_http(v1,v2):
    def routes(environ,start):
        return (v1 if environ["PATH_INFO"].startswith("/v1/") else v2)(environ,start)
    server=make_server("127.0.0.1",0,routes,handler_class=Quiet)
    thread=Thread(target=server.serve_forever,daemon=True)
    thread.start()
    try:
        yield f"http://127.0.0.1:{server.server_port}"
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


def request(origin,path,body=None):
    message=None if body is None else json.dumps(body).encode("ascii")
    headers={} if body is None else {"Content-Type":"application/json"}
    try:
        with urlopen(Request(origin+path,data=message,headers=headers),timeout=8) as response:
            return response.status,response.read(),response.headers
    except HTTPError as error:
        with error:
            return error.code,error.read(),error.headers


def main():
    f=KnownScopeFixture("test_actual_coordinator_restores_after_interrupted_mailbox_and_stops_auth")
    f.setUp()
    f.replace_public_with_legacy_shape()
    port=int(os.environ["FIRESTORE_EMULATOR_HOST"].rsplit(":",1)[1])
    boundary=EmulatorFirestore(port,_DEMO_PROJECT)
    now=datetime(2026,12,13,tzinfo=timezone.utc)
    clock=lambda:now
    writer=DurableExpertPublisher(f.db,SPEC,Renderer(),clock)
    v1=create_gateway(writer,PublicExpertCatalog(f.db,b"e"*32,clock),_no_identity)
    v2=make_publication_wsgi(boundary,_no_identity,clock=clock)

    config={
        ("config","community"):{"enabled":True,"publicReadEnabled":True,"writesEnabled":True},
        ("config","expertMedia"):{"enabled":True,"publicReadEnabled":True,"pilotUids":[f.uid,f.neighbor]},
        ("config","expertRecipeQueue"):{"enabled":True},
    }
    for path,values in config.items():
        f.put(path,values)
    legacy={}
    for uid in (f.uid,f.neighbor):
        public_id,design,_,parent,child,catalog=writer.paths(uid,2)
        draft=f.get(f.vector)[0].fields | {"ownerUid":uid,"slot":"2","title":"Pointer 2",
                                               "status":"draft","createdAt":stamp(now),"updatedAt":stamp(now)}
        f.put(design,draft)
        actor=Principal(uid,True)
        review=writer.generate(actor,wire=json.dumps(dict(version=1,slot=2,format=0,subject=5,
                      style=6,palette=7,motion=0,seed=42,confirmed=True)).encode("ascii"))
        assert writer.publish(actor,receipt=review.receipt,reviewed_sha256=review.media["sha256"],
                              confirmed=True)==public_id
        legacy[uid]=(parent,child,catalog)
    png=render_fixture("image/png")
    media,review,job=f.get(f.media,f.review,f.job)
    digest=sha256(png).hexdigest()
    f.put(f.media,media.fields|{"payload":png,"sha256":digest})
    f.put(f.review,review.fields|{"payload":png,"sha256":digest})
    f.put(f.job,job.fields|{"reviewSha256":digest})
    pub=f.media[-1]
    before_neighbor=f.get(*legacy[f.neighbor])
    legacy_feed="/v1/community/expert/catalog"
    modern_feed="/v2/community/expert/catalog"
    direct="/v2/community/expert/public/"+pub

    with guest_http(v1,v2) as origin,TemporaryDirectory() as folder:
        def read_ids(path,data=None):
            code,body,_=request(origin,path,data)
            assert code==200,(code,body)
            return {item["id"] for item in json.loads(body)["items"]}

        assert read_ids(legacy_feed,{"limit":20,"order":"newest"})=={f.uid+"_2",f.neighbor+"_2"}
        assert read_ids(modern_feed)=={pub}
        code,payload,headers=request(origin,direct)
        assert (code,payload,headers["Cache-Control"])==(200,png,"no-store")
        download=Path(folder)/"already-downloaded.png"
        download.write_bytes(payload)

        # Own synthetic guest-policy seed is not part of the closed erasure
        # root allowlist. No real Rules/config toggles are represented.
        f.db.transact(lambda _:(None,[{"delete":f.db.path(path)} for path in config]))
        f.store.start_verified(f.identity,confirm=True)
        f.step_to(f.worker(),Phase.VERIFY)
        restarted=f.worker()
        assert restarted.step(f.now)=="retry"
        assert restarted.last_historical_clear and restarted.last_verified[2].known_public_vector_backup_clear
        assert f.get(*legacy[f.uid],f.media)==[None]*4
        assert f.get(*legacy[f.neighbor])==before_neighbor
        assert f.uid in f.auth  # Full Auth-last deliberately not run.
        for path,values in config.items():
            f.put(path,values)

        assert read_ids(legacy_feed,{"limit":20,"order":"newest"})=={f.neighbor+"_2"}
        assert read_ids(modern_feed)==set()
        code,body,headers=request(origin,direct)
        assert (code,body,headers["Cache-Control"])==(404,b'{"status":"not_found"}',"no-store")
        assert download.read_bytes()==png
        with Image.open(download) as still:
            assert still.format=="PNG" and still.size==(8,8)

    print("V1 actual guest HTTP owner 2→1 with neighbor retained; V2 guest HTTP catalog 1→0 and direct 200→404; preexisting downloaded copy unchanged; fresh VERIFY and Auth held.")


if __name__=="__main__":
    main()
