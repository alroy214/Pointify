import {test} from 'node:test';
import assert from 'node:assert/strict';
import {planModeration} from '../src/moderation-plan.mjs';
const fixture = {
  "designs/alice_1": {
    "status": "published",
    "updatedAt": "10:1",
    "rating": 3
  },
  "designs/alice_1/reports/bob": {
    "createdAt": "20:1",
    "reason": "abuse"
  },
  "designs/alice_1/comments/charlie": {
    "updatedAt": "30:1",
    "text": "reviewed comment"
  },
  "designs/alice_1/commentReports/bob": {
    "createdAt": "40:1",
    "targetUid": "charlie",
    "reason": "spam"
  }
};
const cases = [
  {
    "name": "dismiss resolves only the reviewed report",
    "decision": {
      "kind": "design",
      "action": "dismiss",
      "reportRevision": "20:1"
    },
    "expected": [
      {
        "type": "delete",
        "path": "designs/alice_1/reports/bob"
      }
    ]
  },
  {
    "name": "hide preserves rating and all descendants",
    "decision": {
      "kind": "design",
      "action": "hideDesign",
      "reportRevision": "20:1",
      "targetRevision": "10:1"
    },
    "expected": [
      {
        "type": "hideDesign",
        "path": "designs/alice_1",
        "expectedStatus": "published"
      },
      {
        "type": "delete",
        "path": "designs/alice_1/reports/bob"
      }
    ]
  },
  {
    "name": "remove precisely the reviewed comment",
    "decision": {
      "kind": "comment",
      "action": "removeComment",
      "reportRevision": "40:1",
      "targetRevision": "30:1"
    },
    "expected": [
      {
        "type": "delete",
        "path": "designs/alice_1/comments/charlie"
      },
      {
        "type": "delete",
        "path": "designs/alice_1/commentReports/bob"
      }
    ]
  },
  {
    "name": "reject stale target revision",
    "decision": {
      "kind": "comment",
      "action": "removeComment",
      "reportRevision": "40:1",
      "targetRevision": "old"
    },
    "error": "Target missing or changed"
  },
  {
    "name": "reject stale report",
    "decision": {
      "kind": "design",
      "action": "dismiss",
      "reportRevision": "old"
    },
    "error": "Report missing or changed"
  },
  {
    "name": "reject mismatched action",
    "decision": {
      "kind": "comment",
      "action": "hideDesign",
      "reportRevision": "40:1"
    },
    "error": "Action does not match report"
  },
  {
    "name": "reject injected path",
    "decision": {
      "kind": "design",
      "action": "dismiss",
      "reportRevision": "20:1",
      "designId": "alice_1/other"
    },
    "error": "Invalid moderation decision"
  },
  {
    "name": "reject unsupported automatic penalty",
    "decision": {
      "kind": "design",
      "action": "ban",
      "reportRevision": "20:1"
    },
    "error": "Invalid moderation decision"
  },
  {
    "name": "allow dismissal of report for missing comment",
    "decision": {
      "kind": "comment",
      "action": "dismiss",
      "reportRevision": "40:1"
    },
    "omit": "designs/alice_1/comments/charlie",
    "expected": [
      {
        "type": "delete",
        "path": "designs/alice_1/commentReports/bob"
      }
    ]
  },
  {
    "name": "do not remove a missing comment",
    "decision": {
      "kind": "comment",
      "action": "removeComment",
      "reportRevision": "40:1",
      "targetRevision": "30:1"
    },
    "omit": "designs/alice_1/comments/charlie",
    "error": "Target missing or changed"
  }
];
for (const c of cases) test(c.name, () => {
  const snapshot = {...fixture};
  if (c.omit) delete snapshot[c.omit];
  const decision = {designId:'alice_1',reporterUid:'bob',...c.decision};
  if (c.error) assert.throws(() => planModeration(snapshot,decision),new RegExp(c.error));
  else {
    const plan = planModeration(snapshot,decision);
    assert.deepEqual(plan.operations,c.expected);
    assert.equal(plan.preconditions.length,decision.action === 'dismiss' ? 1 : 2);
  }
});
