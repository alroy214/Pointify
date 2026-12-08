import { test } from 'node:test';
import { toCommunityDraft, toPortableProfile } from '../src/profile-contract.mjs';

function runContractTests(){
 const p={format:"pointify-profile",version:1,name:"Test",shape:"ModernDex",fill:-1,outline:-16777216,size:64,stroke:4,opacity:.1,x:.9900000095367432,y:0,image:null};
 const opt={ownerUid:"alice",slot:"10",timestamp:{sentinel:true},description:"",category:"dex"};
 const cases=[];
 function check(name,fn){fn();cases.push(name)}
 function ok(x){if(!x)throw Error("Assertion failed")}
 function rejects(fn){let failed=false;try{fn()}catch{failed=true}ok(failed)}
 const draft=toCommunityDraft(p,opt);const published={...draft.metadata,status:"published",rating:42};
 check("draft initializes rating at zero",()=>ok(draft.metadata.rating===0));
 check("invalid rating rejected",()=>{for(const rating of [-1,1.5,"42"])rejects(()=>toPortableProfile({...published,rating},null))});
 check("vector round trip at numeric boundaries",()=>ok(JSON.stringify(toPortableProfile(published,null))===JSON.stringify({...p,name:"Pointer 10"})));
 check("private identity and social fields excluded",()=>ok(!("ownerUid" in toPortableProfile(published,null))&&!("description" in toPortableProfile(published,null))&&!("rating" in toPortableProfile(published,null))));
 check("draft cannot be downloaded",()=>rejects(()=>toPortableProfile(draft.metadata,null)));
 check("hidden cannot be downloaded",()=>rejects(()=>toPortableProfile({...published,status:"hidden"},null)));
 check("local names never leave the device; free text rejected",()=>{ok(draft.metadata.title==="Pointer 10"&&draft.metadata.description==="");rejects(()=>toCommunityDraft(p,{...opt,description:"private text"}))});
 check("unknown portable fields rejected",()=>rejects(()=>toCommunityDraft({...p,id:"local-secret"},opt)));
 check("invalid color and nonfinite geometry rejected",()=>{rejects(()=>toCommunityDraft({...p,fill:0},opt));rejects(()=>toCommunityDraft({...p,x:NaN},opt));rejects(()=>toCommunityDraft({...p,size:"28"},opt))});
 check("invalid names rejected and valid emoji supported",()=>{for(const name of ["\u202eabc","\ud800","\u200b"," "])rejects(()=>toCommunityDraft({...p,name},opt));ok(toCommunityDraft({...p,name:"🖱️"},opt).metadata.title==="Pointer 10")});
 check("exact 50 KiB accepted; larger rejected",()=>{const max="A".repeat(68267)+"=";ok(toCommunityDraft({...p,image:max},opt).metadata.hasImage);rejects(()=>toCommunityDraft({...p,image:"A".repeat(68268)},opt))});
 check("noncanonical base64 rejected",()=>{for(const image of ["AB==","AAB=","AA==\n","AAA",""])rejects(()=>toCommunityDraft({...p,image},opt))});
 check("image presence must match metadata",()=>{rejects(()=>toPortableProfile(published,"AA=="));rejects(()=>toPortableProfile({...published,hasImage:true},null));ok(toPortableProfile({...published,hasImage:true},"AA==").image==="AA==")});
 check("invalid slot and identity rejected",()=>{for(const slot of ["0","11",1])rejects(()=>toCommunityDraft(p,{...opt,slot}));rejects(()=>toCommunityDraft(p,{...opt,ownerUid:"a/b"}))});
 check("unknown community fields rejected",()=>rejects(()=>toPortableProfile({...published,stars:1000},null)));
 return cases;
}

test('portable profile contract',()=>{ for(const name of runContractTests()) console.log('PASS '+name); });
