// Pointify V3 exact private-design deletion: REVIEW FIXTURE ONLY.
// Run: node docs/review/named-design-delete-contract.mjs
// No deployed endpoint, SDK, Rules write, activation flag, or customer data.
//
// V2: pointifyPrivateBackups/{uid}/snapshots/named stores schema/revision/
// opaque payload bytes. Rules enforce +1 but cannot validate a design delta or
// prevent a legacy replay that reads the new revision. Do not patch that blob.
//
// Proposed cutover (per verified UID + trusted account generation): seal V2
// create/update and stale replay with an owner-specific server-side migration
// fence before exporting any V3 state; leave unavailable while seeding bounded,
// stable profile/design rows, verify exact IDs/counts, and retire the old payload
// before activating V3. Prevent ordinary V2 readers re-exposing retired data;
// preserve authorized erasure cleanup. Never activate both write paths at once.
// No production integration until migration, authorization, Rules and all
// races are proven on an emulator under an independent review.
//
// Client: deleteConfirmed(scope, designId, expectedRevision, operationId).
// The service derives verified identity and current account generation from
// trusted auth/inventory, never from the body. Within one server transaction,
// read the owner fence and exact profile/design row, CAS the observed revision,
// remove its payload, and write its permanent, metadata-only tombstone. Other
// rows are not written. A stable operation ID enables retry after lost reply.
// The UI gives success only on a separate authenticated, non-cached exact
// readback of the owner generation/profile/design/op/revision. Missing or
// mismatched data is NOT success. Old clients must not recreate a deleted ID;
// later deliberate new designs receive new IDs. Do not affect public gallery,
// other profiles, local copies, or account-erasure operations.

import assert from 'node:assert/strict';

const uuid = x => typeof x === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(x);
const validDesign = x => typeof x === 'string' && /^[A-Za-z0-9_-]{1,128}$/.test(x);

function activeOwner(db, identity, enabled) {
  if (!enabled || !identity || identity.verified !== true || typeof identity.uid !== 'string') return null;
  const gen = db.owners.get(identity.uid);
  return gen?.state === 'active' && gen.schema === 3 && !gen.legacyWritable && gen.id === identity.generation
    ? gen : null;
}

function ack(gen, request, row) {
  return { kind:'ack', generation:gen.id, profile:request.profile,
    design:request.design, operation:row.operation, revision:row.revision };
}

// Fixture operations are synchronous; the deployed adapter requires a real
// atomic store transaction spanning the owner fence and exact design row.
export function deleteExact(db, identity, request, enabled = false) {
  const gen = activeOwner(db, identity, enabled);
  if (!gen) return { kind:'unavailable' };
  if (!request || !uuid(request.profile) || !uuid(request.operation) || !validDesign(request.design)
      || !Number.isSafeInteger(request.expectedRevision) || request.expectedRevision < 1) return { kind:'invalid' };
  const profile = gen.profiles.get(request.profile);
  const old = profile?.get(request.design);
  if (!old) return { kind:'not-found' };
  if (old.deleted) return old.operation === request.operation && old.revision - 1 === request.expectedRevision
    ? ack(gen, request, old) : { kind:'conflict' };
  if (old.revision !== request.expectedRevision || old.revision >= Number.MAX_SAFE_INTEGER) return { kind:'conflict' };
  const tombstone = { deleted:true, operation:request.operation, revision:old.revision + 1 };
  profile.set(request.design, tombstone);
  return ack(gen, request, tombstone);
}

export function recoveredAck(db, identity, request, reply, enabled = false) {
  const gen = activeOwner(db, identity, enabled);
  if (!gen || reply?.kind !== 'ack' || reply.generation !== gen.id
      || reply.profile !== request.profile || reply.design !== request.design
      || reply.operation !== request.operation || reply.revision !== request.expectedRevision + 1) return false;
  const row = gen.profiles.get(reply.profile)?.get(reply.design);
  return row?.deleted === true && row.operation === reply.operation && row.revision === reply.revision;
}

export function updateExact(db, identity, request, enabled = false) {
  const gen = activeOwner(db, identity, enabled);
  if (!gen || !request || !uuid(request.profile) || !validDesign(request.design)
      || !Number.isSafeInteger(request.expectedRevision) || request.expectedRevision < 0
      || request.expectedRevision >= Number.MAX_SAFE_INTEGER) return false;
  const profile = gen.profiles.get(request.profile);
  const old = profile?.get(request.design);
  if (!profile || old?.deleted || (old?.revision ?? 0) !== request.expectedRevision) return false;
  profile.set(request.design, { deleted:false, revision:request.expectedRevision + 1, payload:request.payload });
  return true;
}

const p = '11111111-1111-1111-1111-111111111111';
const q = '22222222-2222-2222-2222-222222222222';
const op = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
const op2 = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
const row = (payload,revision=1) => ({deleted:false,payload,revision});
const a = {id:21,schema:3,state:'active',legacyWritable:false,profiles:new Map([
  [p,new Map([['dragon',row('synthetic-target',3)],['cloud',row('sentinel')]])],
  [q,new Map([['dragon',row('other-profile')]])],
])};
const b = {id:41,schema:3,state:'active',legacyWritable:false,profiles:new Map([
  [p,new Map([['dragon',row('other-owner',3)]])],
])};
const db = {owners:new Map([['owner',a],['other',b]])};
const i = {uid:'owner',verified:true,generation:21};
const req = {profile:p,design:'dragon',operation:op,expectedRevision:3};
let count = 0;
const check = (result, label) => { assert.ok(result, label); count++; };
check(deleteExact(db,i,req).kind === 'unavailable', 'default off');
check(deleteExact(db,{...i,verified:false},req,true).kind === 'unavailable', 'unverified session');
check(deleteExact(db,{...i,generation:20},req,true).kind === 'unavailable', 'old generation');
check(deleteExact(db,i,{...req,profile:'../outside'},true).kind === 'invalid', 'invalid profile');
check(deleteExact(db,i,{...req,expectedRevision:2},true).kind === 'conflict', 'stale revision');
a.legacyWritable = true;
check(deleteExact(db,i,req,true).kind === 'unavailable', 'legacy writes not fenced');
a.legacyWritable = false;
const receipt = deleteExact(db,i,req,true);
check(receipt.kind === 'ack' && receipt.revision === 4, 'exact deletion');
check(!('payload' in a.profiles.get(p).get('dragon')), 'payload removed');
check(recoveredAck(db,i,req,receipt,true), 'exact readback');
check(!recoveredAck(db,i,req,{...receipt,profile:q},true), 'wrong profile receipt');
check(!recoveredAck(db,i,req,{...receipt,generation:41},true), 'wrong generation receipt');
check(deleteExact(db,i,{...req},true).kind === 'ack', 'idempotent retry');
check(deleteExact(db,i,{...req,operation:op2},true).kind === 'conflict', 'no unrelated operation receipt');
check(!updateExact(db,i,{...req,expectedRevision:3,payload:'old'},true), 'stale replay fenced');
check(!updateExact(db,i,{...req,expectedRevision:4,payload:'refreshed'},true), 'read-then-retry fenced');
check(a.profiles.get(p).get('cloud').payload === 'sentinel', 'other design preserved');
check(a.profiles.get(q).get('dragon').payload === 'other-profile', 'other profile preserved');
check(b.profiles.get(p).get('dragon').payload === 'other-owner', 'other owner preserved');
a.state = 'erasing';
check(!recoveredAck(db,i,req,receipt,true), 'erasure fences readback');
console.log('PASS ' + count + ' synthetic account-design deletion cases');
