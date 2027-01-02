"""One narrow synthetic allocation test, no network, provider or real private records."""
import unittest
from types import SimpleNamespace
from unittest.mock import patch
from firestore_server import Document, Timestamp
import native_owner_allocation_preflight as n

VERSION='2026-12-29T00:00:00.000000Z'
UID='synthetic_owner'
ALIAS='a'*32
POINTER={'shape':'Cross','fill':-11828540,'outline':-14142134,'size':38.0,'stroke':3.0,'opacity':1.0,'x':.5,'y':.5}
EXPECTED='917cd4f1fcfd74f4bc214d7a025b6b571626e7b5671aec6dfa60341265c8fac8'

class Fake:
    prefix=n.PREFIX
    def __init__(self):
        self.masked=[]
        self.db={('config','community'):Document(VERSION,{'enabled':True,'publicReadEnabled':True,'writesEnabled':True}),
                 ('pointifyPrivateBackups',UID,'snapshots','named'):Document(VERSION,{'schema':2,'revision':1,'accountCreatedAtMs':1,'updatedAt':Timestamp(VERSION),'payload':b'never read'})}
    def read(self,tx,*paths,mask,require_complete):
        assert tx=='fixture' and require_complete is True and 1<=len(paths)<=16
        assert 'payload' not in mask
        self.masked.append((paths,tuple(mask)))
        return [None if (r:=self.db.get(path)) is None else Document(r.version,{k:v for k,v in r.fields.items() if k in mask}) for path in paths]
    def transact(self,callback,*,read_only):
        assert read_only is True
        result,writes=callback('fixture'); assert writes==[]
        return result
    def design(self,status,pointer=POINTER):
        self.db[('designs',UID+'_1')]=Document(VERSION,{'ownerUid':UID,'slot':'1','status':status,'version':1,'hasImage':False,'pointer':pointer,'createdAt':Timestamp(VERSION)})

class OwnerAllocationTest(unittest.TestCase):
    def read(self,db):
        scope=SimpleNamespace(alias=ALIAS,uid=UID,generation=1,public_name=n.OWNER,cursor_key=b'x'*32)
        with patch.object(n,'resolve_creator_enrollment',return_value=scope):
            return n.read_owner_allocation(db,reviewed_alias=ALIAS,candidate_sha256=EXPECTED)
    def test_exact_recipe_all_ten_and_hidden_duplicate(self):
        self.assertEqual(n.recipe_digest(POINTER),EXPECTED)
        self.assertEqual(n.recipe_digest(POINTER|{'size':38}),EXPECTED)
        db=Fake(); fresh=self.read(db)
        self.assertTrue(fresh['ready']); self.assertEqual(fresh['slotsChecked'],10); self.assertEqual(fresh['freeCount'],10)
        self.assertTrue(fresh['newOperationCheckDeferred']); self.assertNotIn(UID,str(fresh)); self.assertNotIn(ALIAS,str(fresh)); self.assertEqual(len(fresh['slotSnapshotSha256']),64)
        self.assertEqual([len(paths) for paths,_ in db.masked],[1,1,10,10,10])
        db.design('hidden'); blocked=self.read(db)
        self.assertFalse(blocked['ready']); self.assertFalse(blocked['recipeAbsent']); self.assertEqual(blocked['hiddenCount'],1); self.assertEqual(blocked['freeCount'],9)
    def test_bank_missing_and_orphan_head_never_green(self):
        db=Fake(); del db.db[('pointifyPrivateBackups',UID,'snapshots','named')]
        self.assertEqual(self.read(db),{'schema':1,'ready':False,'bankExists':False})
        db=Fake(); db.db[('regularGalleryHeads',UID+'_1')]=Document(VERSION,{'schema':1,'operationId':'c'*64,'committedAt':Timestamp(VERSION)})
        with self.assertRaises(n.Unavailable): self.read(db)
    def test_disabled_factory_never_calls_provider(self):
        app=n.make_preview_native_owner_allocation(lambda: self.fail('provider called'))
        observed=[]; body=app({'PATH_INFO':n.ROUTE},lambda status,headers: observed.append(status))
        self.assertEqual(observed,['404 Not Found']); self.assertEqual(body,[b'{"status":"not_found"}'])

if __name__=='__main__': unittest.main()
