import { test } from 'node:test';
import assert from 'node:assert/strict';
import { deploymentPlan } from '../src/preview-deploy-plan.mjs';

test('default is a non-executing preview-only plan', () => {
  assert.deepEqual(deploymentPlan([]), { execute: false, project: 'pointify-community-preview' });
});
test('explicit confirmation fixes target, config and services', () => {
  const plan = deploymentPlan(['--confirm', 'pointify-community-preview']);
  assert.equal(plan.execute, true);
  assert.deepEqual(plan.args, ['deploy', '--only', 'firestore', '--project', 'pointify-community-preview', '--config', 'firebase.json']);
});
test('reject production, aliases, extra options and missing confirmation', () => {
  for (const args of [
    ['--confirm','pointify-community'], ['--confirm','default'],
    ['--confirm'], ['--project','pointify-community-preview'],
    ['--confirm','pointify-community-preview','--force'],
    ['--confirm','pointify-community-preview','--project','pointify-community'],
  ]) assert.throws(() => deploymentPlan(args));
});
