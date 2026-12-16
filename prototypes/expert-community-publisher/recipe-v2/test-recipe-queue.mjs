import assert from 'node:assert/strict';
import {after, before, test} from 'node:test';
import {deleteApp, initializeApp} from 'firebase/app';
import {Bytes, connectFirestoreEmulator, doc, getDocFromServer, getFirestore, serverTimestamp, setDoc, updateDoc} from 'firebase/firestore';

const projectId = 'demo-pointify-recipe-queue';
const port = Number(process.env.FIRESTORE_EMULATOR_HOST?.match(/^127\.0\.0\.1:(\d+)$/)?.[1]);
assert(port > 0);
const apps = [];
function client(name, uid, emailVerified = true) {
    const app = initializeApp({projectId, apiKey:'demo-pointify-recipe-queue'}, name);
    apps.push(app);
    const db = getFirestore(app);
    connectFirestoreEmulator(db, '127.0.0.1', port,
        uid ? {mockUserToken:{sub:uid,email_verified:emailVerified}} : {});
    return db;
}
const owner = client('owner','alice');
const other = client('other','bob');
const guest = client('guest');
const unverified = client('unverified','alice',false);
const ref = (db, slot = '1', uid = 'alice') => doc(db,'expertRecipeRequests',uid,'slots',slot);
const fail = p => assert.rejects(p, e => e.code === 'permission-denied');
const recipe = () => ({version:2, model:1, tokenIds:[5,6,0,0,0,0,0,0,0,0,0,0], seed:4294967295,
    format:1, motion:1, hotX:8, hotY:8});
const envelope = (r = recipe()) => ({ownerUid:'alice', createdAt:serverTimestamp(), recipe:r});
const flag = {booleanValue:true};
async function seed(path, fields) {
    const res = await fetch('http://' + process.env.FIRESTORE_EMULATOR_HOST +
        '/v1/projects/' + projectId + '/databases/(default)/documents/' + path,
        {method:'PATCH',headers:{authorization:'Bearer owner','content-type':'application/json'},body:JSON.stringify({fields})});
    assert.equal(res.ok, true, await res.text());
}
before(async () => {
    await seed('config/community',{enabled:flag,writesEnabled:flag,publicReadEnabled:flag});
    await seed('config/expertRecipeQueue',{enabled:flag,pilotUids:{arrayValue:{values:[{stringValue:'alice'}]}}});
});
after(async () => Promise.all(apps.map(deleteApp)));

test('only verified owner can create and read a reviewed-format recipe, no later edits', async () => {
    const png = {...recipe(),format:0,motion:0};
    await setDoc(ref(owner), envelope(png));
    await setDoc(ref(owner,'2'), envelope());
    assert.equal((await getDocFromServer(ref(owner))).get('recipe.format'),0);
    assert.equal((await getDocFromServer(ref(owner,'2'))).get('recipe.format'),1);
    await fail(getDocFromServer(ref(guest)));
    await fail(getDocFromServer(ref(other)));
    await fail(setDoc(ref(guest,'3'),envelope()));
    await fail(setDoc(ref(other,'3'),envelope()));
    await fail(setDoc(ref(unverified,'3'),envelope()));
    await fail(setDoc(ref(owner,'11'),envelope()));
    await fail(updateDoc(ref(owner),{'recipe.seed':42}));
});
test('file data, URL, metadata, tampered fields and invalid parameters never enter the queue', async () => {
    const cases = [
        {...envelope(),png:Bytes.fromUint8Array(new Uint8Array([137,80,78,71]))},
        {...envelope(),payloadBase64:'R0lGODlh'},
        envelope({...recipe(),url:'https://example.invalid/file.gif'}),
        envelope({...recipe(),prompt:'not allowed'}),
        envelope({...recipe(),seed:4294967296}),
        envelope({...recipe(),seed:1.4}),
        envelope({...recipe(),tokenIds:[5,1,0,0,0,0,0,0,0,0,0,0]}),
        envelope({...recipe(),tokenIds:[5,10947,0,0,0,0,0,0,0,0,0,0]}),
        envelope({...recipe(),tokenIds:[5,'6',0,0,0,0,0,0,0,0,0,0]}),
        envelope({...recipe(),tokenIds:[5,6]}),
        envelope({...recipe(),tokenIds:[5,0,6,0,0,0,0,0,0,0,0,0]}),
        envelope({...recipe(),hotX:18}),
        envelope({...recipe(),format:0}),
        envelope({...recipe(),version:1}),
        {...envelope(),ownerUid:'bob'},
    ];
    for (const candidate of cases) await fail(setDoc(ref(owner,'3'),candidate));
});
test('no direct writes of public rasters, legacy raster downloads still work', async () => {
    const bytes = Bytes.fromUint8Array(new Uint8Array([137,80,78,71]));
    for (const path of [
        'expertPublications/alice_2/media/current','expertCatalog/alice_2',
        'expertPresetRegistry/forged/payload/current','designs/alice_2/payload/icon',
    ]) await fail(setDoc(doc(owner,path),{payload:bytes,status:'published'}));
    await seed('designs/legacy',{ownerUid:{stringValue:'member'},hasImage:flag,status:{stringValue:'published'}});
    await seed('designs/legacy/payload/icon',{png:{bytesValue:'iVBORw=='}});
    assert.equal((await getDocFromServer(doc(guest,'designs/legacy/payload/icon'))).get('png').toBase64(),'iVBORw==');
});
