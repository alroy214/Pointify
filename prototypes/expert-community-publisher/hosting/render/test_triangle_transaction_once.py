"""Synthetic exact one-transaction adapter fixture; no provider."""
import unittest
from hashlib import sha256
from types import SimpleNamespace
from unittest.mock import patch, Mock
import triangle_masked_diagnostic as d
from firestore_server import FirestoreError

UID="fixture-owner"
GEN=123
STABLE="a"*64
STEM="cursor-"+sha256(("pointify-regular-descriptor-stem-v1\n"+STABLE).encode()).hexdigest()
KEY="b"*64
IDENT=UID+"_3"
BINDING=sha256(("pointify-regular-private-slot-v1\n"+IDENT).encode()).hexdigest()
ROW=dict(schema=1,wireHash=KEY,attempt=2,firstRunId=d.TRIANGLE_RUN_ID,
         firstSource=d.TRIANGLE_SOURCE,runId=d.SECOND_RUN_ID,source=d.TRIANGLE_SOURCE,
         triangleNextSource=d.TRIANGLE_SOURCE,phase="begun")

class DB:
    prefix=d.PREFIX
    def __init__(self, failure=None):
        self.failure=failure
        self.calls=[]
    def request(self,method,suffix,body):
        assert method=="POST"
        self.calls.append(suffix)
        if suffix==":beginTransaction":
            assert body=={"options":{"readOnly":{}}}
            if self.failure=="begin": raise FirestoreError("ABORTED")
            if self.failure=="malformed-begin": return {"transaction":""}
            return {"transaction":"fixture-transaction"}
        if suffix==":rollback":
            assert body=={"transaction":"fixture-transaction"}
            if self.failure=="close": raise FirestoreError("ABORTED")
            if self.failure=="malformed-close": return {"unexpected":True}
            return {}
        raise AssertionError("unexpected operation")
    def read(self,tx,path,*,require_complete):
        assert tx=="fixture-transaction" and require_complete is True
        self.calls.append(path[0])
        if self.failure=="read": raise FirestoreError("ABORTED")
        if path==d._private_owner_path(UID,GEN): data={"alias":d.TRIANGLE_ALIAS}
        elif path==("regularGalleryStableSlots",BINDING): data=dict(designId=IDENT,authGeneration=GEN,stableId=STABLE)
        elif path==(d.COLLECTION,KEY): data=ROW
        else: raise AssertionError("unscoped collection")
        return (SimpleNamespace(fields=data),)
    def transact(self,*a,**kw): raise AssertionError("retrying transaction forbidden")
    def write(self,*a,**kw): raise AssertionError("mutation forbidden")

class SingleTransaction(unittest.TestCase):
    def invoke(self,db):
        event=Mock()
        event.dispatch_inputs.return_value={"event":"synthetic"}
        scope=SimpleNamespace(uid=UID,generation=GEN,alias=d.TRIANGLE_ALIAS)
        with patch.object(d,"resolve_creator_enrollment",return_value=scope),patch.object(d,"TRIANGLE_STEM",STEM), \
             patch.object(d,"_read_current",return_value=event),patch.object(d,"_current",return_value=event), \
             patch.object(d,"triangle_exact_event",return_value=True),patch.object(d,"_key",return_value=KEY):
            return d._read_snapshot(db)
    def test_success_one_begin_and_close(self):
        db=DB()
        self.assertEqual(self.invoke(db),dict(schema=1,status="verified",delivery="accepted",attempt=2,
                                              phase="begun",reviewedPublicPairMatches=True))
        self.assertEqual(db.calls,[":beginTransaction","creatorPortfolioOwnerEnrollments","regularGalleryStableSlots",
                                   d.COLLECTION,":rollback"])
    def test_aborted_begin_never_reopens(self):
        db=DB("begin")
        with self.assertRaises(FirestoreError): self.invoke(db)
        self.assertEqual(db.calls,[":beginTransaction"])
    def test_aborted_read_closes_once_never_reopens(self):
        db=DB("read")
        with self.assertRaises(FirestoreError): self.invoke(db)
        self.assertEqual(db.calls,[":beginTransaction","creatorPortfolioOwnerEnrollments",":rollback"])
    def test_aborted_close_never_returns_proven_result(self):
        db=DB("close")
        with self.assertRaises(FirestoreError): self.invoke(db)
        self.assertEqual(db.calls,[":beginTransaction","creatorPortfolioOwnerEnrollments","regularGalleryStableSlots",
                                   d.COLLECTION,":rollback"])
    def test_malformed_begin_does_not_open_second_transaction(self):
        db=DB("malformed-begin")
        with self.assertRaises(ValueError): self.invoke(db)
        self.assertEqual(db.calls,[":beginTransaction"])
    def test_malformed_close_never_returns_proven_result(self):
        db=DB("malformed-close")
        with self.assertRaises(ValueError): self.invoke(db)
        self.assertEqual(db.calls,[":beginTransaction","creatorPortfolioOwnerEnrollments","regularGalleryStableSlots",
                                   d.COLLECTION,":rollback"])
