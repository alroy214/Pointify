// Pointify reviewed restore provenance and Expert receipt binding.
// Offline source-only protocol fixture. Run: node docs/review/pointify-restored-expert-proof.mjs
// No authority or callback here is wired to production; disabled by default.
//
// Current 1657 source: ExpertStudioPublicationLink.kt keys local links by UID
// and saved ID, and compares an exact revision. NativeCommunityStudioBridge
// computes reviewedSourceId(savedId, ProfileFiles.encode(canonicalProfile)).
// ProfileFiles embeds actual image bytes, not an on-device image ID. Backup
// restore stages new image IDs and changes saved ID when a collision occurs.
// Current Firestore owner job + exact reviewed public-media digest does NOT
// establish that this was the owner's original saved design/revision. Never
// replay a local prefs receipt from a portable or account archive.
//
// Production prerequisites:
// 1. The decoded account inventory supplies trusted session binding and exact
//    owner generation, profile ID, original saved ID, archive revision and
//    post-restore locally committed ID. Ordinary import/export never enters
//    this path. Archive identity fields alone are lookup hints, not credentials.
// 2. A trusted writer records generated provenance and optional publication
//    linkage keyed to owner generation/profile/original ID/exact source revision.
//    Users must not be able to mint these proofs via the private-backup bytes.
//    No match, old backup without proof, or conflicting identity = unknown.
// 3. Re-encode the actual restored profile content with the established Expert
//    canonical name and original saved ID; if conversion changed the bytes, do
//    not bind. Obtain a new local revision from the committed local ID instead
//    of aliasing the wrong ID or copying a foreign receipt.
// 4. A live owner-scoped job/media read must verify exact slot/job/public ID
//    and media digest (including owner-private proof for hidden state). Missing
//    live hidden proof is not authority. Check identity/scope and both local
//    revision/row after awaits, and commit with an atomic local CAS. Recheck
//    current server authority again before any Community mutation.
// 5. Old items lacking an authoritative provenance/design binding stay unknown;
//    original-device local Generated metadata may label only that local copy.
//    No inference from import metadata, title, pixels, public listing or shape.

import assert from 'node:assert/strict';

export async function assessRestore({ session, restore, provider, isCurrent, enabled = false }) {
  const unknown = { origin: 'unknown', rebind: null };
  if (!enabled || !session?.verified || !session.uid || !session.generation || restore?.source !== 'account') return unknown;
  if (!restore.profile || !restore.originalSavedId || !restore.localSavedId
      || !restore.originalSourceRevision || !restore.localSourceRevision || !isCurrent()) return unknown;
  const key = { uid: session.uid, generation: session.generation, profile: restore.profile,
    originalSavedId: restore.originalSavedId, revision: restore.originalSourceRevision };
  // Only the authenticated server/provider adapter supplies the witness. Its
  // scope, exact historical source, and canonical content are checked before use.
  let witness;
  try { witness = await provider.readHistoricalWitness(key); } catch { return unknown; }
  if (!isCurrent() || !witness || !Object.entries(key).every(([k,v]) => witness[k] === v)
      || witness.origin !== 'generated') return unknown;
  const descriptive = { origin: 'ai-generated', rebind: null };
  const receipt = witness.publication;
  if (!receipt || !Number.isInteger(receipt.slot) || receipt.slot < 1 || receipt.slot > 10
      || ![receipt.job,receipt.publicId,receipt.digest].every(v => typeof v === 'string' && /^[0-9a-f]{64}$/.test(v))) return descriptive;
  let live;
  try { live = await provider.readLiveOwnerReceipt({ ...key, slot: receipt.slot }); }
  catch { return isCurrent() ? descriptive : unknown; }
  if (!isCurrent()) return unknown;
  if (!live || !['published','hidden'].includes(live.status) || live.mediaVerified !== true
      || live.uid !== key.uid || live.generation !== key.generation
      || !['slot','job','publicId','digest'].every(k => live[k] === receipt[k])) return descriptive;
  return { origin: 'ai-generated', rebind: { ...key, localSavedId: restore.localSavedId,
    localRevision: restore.localSourceRevision, receipt, status: live.status } };
}

const session = { verified:true, uid:'test-owner', generation:17 };
const restore = { source:'account', profile:'personal', originalSavedId:'original', localSavedId:'collision-remap',
  originalSourceRevision:'exact-source-content', localSourceRevision:'new-local-ID-exact-content' };
const receipt = { slot:2, job:'a'.repeat(64), publicId:'b'.repeat(64), digest:'c'.repeat(64) };
const witness = { uid:session.uid, generation:session.generation, profile:restore.profile, originalSavedId:restore.originalSavedId,
  revision:restore.originalSourceRevision, origin:'generated', publication:receipt };
const live = { ...receipt, uid:session.uid, generation:session.generation, status:'published', mediaVerified:true };
const provider = (w=witness, l=live) => ({ readHistoricalWitness: async () => w, readLiveOwnerReceipt: async () => l });
const input={ session, restore, provider:provider(), isCurrent:()=>true, enabled:true };
const scan=(overrides={})=>assessRestore({...input,...overrides});
const unknown={origin:'unknown',rebind:null};
const descriptive={origin:'ai-generated',rebind:null};
let count=0;
function equal(actual, expected, label){assert.deepEqual(actual,expected,label);count++;}
equal(await scan({enabled:false}),unknown,'default off');
equal(await scan({session:{...session,verified:false}}),unknown,'unverified session');
equal(await scan({restore:{...restore,source:'portable-import',generated:true}}),unknown,'portable flag ignored');
equal(await scan({restore:{...restore,source:'account',generated:true},provider:provider(null)}),unknown,'archive cannot prove itself');
equal(await scan({provider:provider({...witness,uid:'wrong'})}),unknown,'wrong owner');
equal(await scan({provider:provider({...witness,generation:16})}),unknown,'old account generation');
equal(await scan({provider:provider({...witness,profile:'wrong'})}),unknown,'wrong profile');
equal(await scan({provider:provider({...witness,originalSavedId:'wrong'})}),unknown,'wrong original design');
equal(await scan({provider:provider({...witness,revision:'different-content'})}),unknown,'changed canonical content');
equal(await scan({provider:provider({...witness,origin:'imported'})}),unknown,'imported source ignored');
equal(await scan({provider:provider({...witness,publication:null})}),descriptive,'AI label without Community proof');
equal(await scan({provider:provider(witness,{...live,digest:'d'.repeat(64)})}),descriptive,'media mismatch');
equal(await scan({provider:provider(witness,{...live,status:'hidden',mediaVerified:false})}),descriptive,'hidden state without private media proof');
equal(await scan({provider:provider(witness,{...live,slot:3})}),descriptive,'slot mismatch');
equal(await scan({provider:provider(witness,{...live,generation:16})}),descriptive,'live generation mismatch');
let checks=0;
equal(await scan({isCurrent:()=>++checks<3}),unknown,'owner or local content changed during lookup');
equal((await scan()).rebind.localSavedId,restore.localSavedId,'use remapped local ID only after both proofs');
equal((await scan()).rebind.localRevision,restore.localSourceRevision,'bind to actual committed local revision');
equal((await scan({provider:provider(witness,{...live,status:'hidden'})})).rebind.status,'hidden','hidden verified by owner-private media proof');
equal(await scan({provider:{...provider(),readHistoricalWitness:async()=>{throw Error('offline')}}}),unknown,'offline cannot establish provenance');
equal(await scan({provider:{...provider(),readLiveOwnerReceipt:async()=>{throw Error('offline')}}}),descriptive,'offline cannot bind Community receipt');
console.log('PASS ' + count + ' simulated restore provenance cases');
