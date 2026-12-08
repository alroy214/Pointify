import {test} from 'node:test';
import assert from 'node:assert/strict';
import {planAccountDeletion} from '../src/account-cleanup-plan.mjs';

const fixture = {
  "members/alice": {
    "active": true
  },
  "profiles/alice": {},
  "designs/alice_1": {
    "ownerUid": "alice",
    "status": "published",
    "rating": 1
  },
  "designs/alice_1/stars/bob": {},
  "designs/alice_1/payload/icon": {},
  "designs/bob_1": {
    "ownerUid": "bob",
    "status": "published",
    "rating": 2
  },
  "designs/bob_1/stars/alice": {},
  "designs/bob_1/stars/charlie": {},
  "designs/bob_1/comments/alice": {},
  "designs/bob_1/reports/alice": {},
  "designs/bob_2": {
    "ownerUid": "bob",
    "status": "hidden",
    "rating": 1
  },
  "designs/bob_2/stars/alice": {},
  "designs/missing/stars/alice": {},
  "profiles/bob": {}
};

test('isolated cleanup preserves other users and orders dependent operations', () => {
  const plan = planAccountDeletion(fixture, 'alice');
  assert.deepEqual(plan.revoke, {path:'members/alice',value:{accountDeletionHold:true}});
  assert.deepEqual(plan.hideDesigns, ['designs/alice_1']);
  assert.equal(plan.removeAuthLast, 'alice');
  assert.equal(plan.ratingChanges.length, 2);
  assert.deepEqual(plan.ratingChanges.map(x => x.newRating), [1,0]);
  for (const path of ['designs/alice_1/stars/bob','designs/alice_1/payload/icon',
    'designs/bob_1/comments/alice','designs/bob_1/reports/alice',
    'designs/missing/stars/alice','profiles/alice']) {
    assert.ok(plan.deletePaths.includes(path), path);
  }
  assert.equal(plan.deletePaths.at(-1),'designs/alice_1');
  for (const path of ['profiles/bob','designs/bob_1','designs/bob_1/stars/charlie']) {
    assert.ok(!plan.deletePaths.includes(path), path);
  }
  assert.ok(!plan.deletePaths.includes('designs/bob_1/stars/alice'));
});

test('inconsistent counters and invalid UIDs fail closed', () => {
  assert.throws(() => planAccountDeletion(fixture,'alice/bob'));
  assert.throws(() => planAccountDeletion({...fixture,
    'designs/bob_1':{ownerUid:'bob',status:'published',rating:0}},'alice'),
    /Inconsistent rating/);
});

test('already cleaned snapshot produces no duplicate rating decrements', () => {
  const plan = planAccountDeletion({'designs/bob_1':{ownerUid:'bob',
    status:'published',rating:1}},'alice');
  assert.deepEqual(plan.ratingChanges,[]);
  assert.deepEqual(plan.hideDesigns,[]);
});

test('remove incoming and outgoing blocks and reports referencing deleted comments', () => {
  const snapshot = {...fixture,
    'profiles/alice/blocks/bob': {},
    'profiles/bob/blocks/alice': {},
    'profiles/bob/blocks/charlie': {},
    'designs/bob_1/commentReports/alice': {targetUid:'bob'},
    'designs/bob_1/commentReports/charlie': {targetUid:'alice'},
    'designs/bob_1/commentReports/bob': {targetUid:'charlie'}
  };
  const paths = planAccountDeletion(snapshot,'alice').deletePaths;
  for (const path of ['profiles/alice/blocks/bob','profiles/bob/blocks/alice',
    'designs/bob_1/commentReports/alice','designs/bob_1/commentReports/charlie']) {
    assert.ok(paths.includes(path),path);
  }
  assert.ok(!paths.includes('profiles/bob/blocks/charlie'));
  assert.ok(!paths.includes('designs/bob_1/commentReports/bob'));
});
