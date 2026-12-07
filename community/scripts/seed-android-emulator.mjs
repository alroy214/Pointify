// Disposable local fixture only. No service-account credentials or live project.
import {initializeApp, deleteApp} from 'firebase/app';
import {getAuth, connectAuthEmulator, createUserWithEmailAndPassword, sendEmailVerification, applyActionCode} from 'firebase/auth';
import {initializeTestEnvironment} from '@firebase/rules-unit-testing';
import {doc,setDoc,Timestamp} from 'firebase/firestore';
import {readFileSync} from 'node:fs';
const projectId='demo-pointify-community';
const app=initializeApp({projectId,apiKey:'fake-demo-key',appId:'1:1234567890:web:demo'},'seed');
const auth=getAuth(app);
connectAuthEmulator(auth,'http://127.0.0.1:9099',{disableWarnings:true});
const password='DemoOnly-Pointify-123!';
const env=await initializeTestEnvironment({projectId,firestore:{rules:readFileSync('firestore.rules','utf8')}});
try {
  const accounts=[];
  for(const name of ['alice','bob','stranger']){
    const email=name+'@pointify-demo.invalid';
    const {user}=await createUserWithEmailAndPassword(auth,email,password);
    await sendEmailVerification(user);
    const response=await fetch('http://127.0.0.1:9099/emulator/v1/projects/'+projectId+'/oobCodes');
    if(!response.ok) throw Error('Unable to retrieve demo email verification codes');
    const {oobCodes}=await response.json();
    const code=oobCodes.find(x=>x.email===email)?.oobCode;
    if(!code) throw Error('Missing demo verification code');
    await applyActionCode(auth,code);
    accounts.push({uid:user.uid,name});
  }
  await env.withSecurityRulesDisabled(async ctx=>{
    const db=ctx.firestore();
    await setDoc(doc(db,'config/community'),{enabled:true,writesEnabled:true});
    for(const account of accounts.filter(x=>x.name!=='stranger')){
      await setDoc(doc(db,'members',account.uid),{active:true,expiresAt:Timestamp.fromMillis(Date.now()+3600000)});
      await setDoc(doc(db,'profiles',account.uid),{displayName:account.name,bio:'',updatedAt:Timestamp.now()});
    }
  });
} finally { await env.cleanup(); await deleteApp(app); }
