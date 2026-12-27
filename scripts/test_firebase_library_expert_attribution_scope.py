import copy
import unittest
from dataclasses import replace

from firebase_library_expert_attribution_scope import (
    _DerivedCreatorRead, _batch, _expert_query, _owner_docs, _probe_docs,
    OWNER_MASK, REGULAR_MASK, allows_expert_attribution_extension,
)
from creator_portfolio_enrollment import _private_owner_path, _alias_path


class ExpertAttributionReadScopeTest(unittest.TestCase):
    def setUp(self):
        self.scope = _DerivedCreatorRead('T'*32, '1'*64, 'fixtureOwner', 123,
                                        '2'*32, (1, 10))

    def allow(self, suffix, body, scope=None, enabled=True, method='POST'):
        return allows_expert_attribution_extension(method, suffix, body,
                                                    scope=scope or self.scope, enabled=enabled)

    def test_exact_derived_batches_and_query_only(self):
        s = self.scope
        batch = lambda paths, mask=None: _batch(s.transaction, paths, mask)
        batches = [batch(_owner_docs(s.uid), OWNER_MASK), batch([_private_owner_path(s.uid,s.generation)]),
                   batch([_alias_path(s.alias)]), batch([('config','expertRecipeQueue')],('enabled',)),
                   batch([('designs',s.uid+'_'+str(slot)) for slot in range(1,11)],REGULAR_MASK),
                   batch(_probe_docs(s.uid,s.eligible_regular),('schema',))]
        for data in batches:
            with self.subTest(data=data):
                self.assertTrue(self.allow(':batchGet',data))
                self.assertFalse(self.allow(':batchGet',data,enabled=False))
                self.assertFalse(self.allow(':batchGet',dict(data,transaction='X'*32)))
                self.assertFalse(self.allow(':batchGet',data,method='GET'))
        self.assertTrue(self.allow(':runQuery',_expert_query(s)))
        continuation = replace(s,expert_page=1,previous_expert='3'*64)
        self.assertTrue(self.allow(':runQuery',_expert_query(continuation),scope=continuation))
        self.assertFalse(self.allow(':runQuery',_expert_query(continuation)))
        self.assertFalse(self.allow(':runQuery',_expert_query(continuation),scope=replace(continuation,expert_page=8)))

    def test_ten_regular_slots_never_admit_twenty_document_read(self):
        s = replace(self.scope, eligible_regular=tuple(range(1, 11)))
        paths = _probe_docs(s.uid, s.eligible_regular)
        self.assertFalse(self.allow(':batchGet', _batch(s.transaction, paths, ('schema',)), scope=s))
        for chunk in (paths[:16], paths[16:]):
            self.assertTrue(self.allow(':batchGet', _batch(s.transaction, chunk, ('schema',)), scope=s))
        self.assertFalse(self.allow(':batchGet', _batch(s.transaction, paths[2:18], ('schema',)), scope=s))

    def test_wrong_owner_generation_alias_scope_and_write_rejected(self):
        s = self.scope
        for data in (_batch(s.transaction,_owner_docs('otherOwner'),OWNER_MASK),
                     _batch(s.transaction,[_private_owner_path(s.uid,124)]),
                     _batch(s.transaction,[_alias_path('3'*32)]),
                     _batch(s.transaction,[('profiles',s.uid)]),
                     _batch(s.transaction,_probe_docs(s.uid,(2,)),('schema',))):
            self.assertFalse(self.allow(':batchGet',data))
        self.assertFalse(self.allow(':batchGet',_batch(s.transaction,[_alias_path(s.alias)]),scope=replace(s,alias=None)))
        query = _expert_query(s)
        wrong = copy.deepcopy(query)
        wrong['structuredQuery']['where']['fieldFilter']['value']['stringValue']='4'*64
        self.assertFalse(self.allow(':runQuery',wrong))
        self.assertFalse(self.allow(':commit',{'transaction':s.transaction,'writes':[]}))
        self.assertFalse(self.allow(':beginTransaction',{'options':{'readOnly':{}}}))
        self.assertFalse(self.allow(':rollback',{'transaction':s.transaction}))
        self.assertFalse(allows_expert_attribution_extension('POST',':runQuery',query,enabled=True))


if __name__ == '__main__':
    unittest.main()
