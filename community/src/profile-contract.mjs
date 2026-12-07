// Reference mapping only. Input is an already strictly parsed .pointify object.
// This module does not parse raw JSON, validate image contents, authenticate,
// construct Firestore Bytes, or save/apply a design. Use native ProfileFiles
// and LocalImages for final import and normalized image validation.
// Firestore security rules remain the server-side authority.
const SHAPES=["Arrow","ClassicArrow","SlimArrow","LinkHand","TextBeam","Dot","Diamond","Ring","Cross","Triangle","ModernDex"];
const FIELDS=["shape","fill","outline","size","stroke","opacity","x","y"];
const CATEGORIES=["classic","minimal","dex","creative","other"];
const MAX_IMAGE=51200;
const ALPHABET="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

function requireCondition(condition,message){if(!condition)throw new Error(message)}

function exactKeys(value,keys){requireCondition(value!==null && typeof value==="object" && !Array.isArray(value),"Expected object");const actual=Object.keys(value);requireCondition(actual.length===keys.length&&keys.every(k=>Object.prototype.hasOwnProperty.call(value,k)),"Unexpected or missing fields")}

function title(value){requireCondition(typeof value==="string","Invalid title");const name=value.trim();requireCondition(name.length>=1&&name.length<=40&&!/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/u.test(name)&&!/[\ud800-\udfff]/u.test(name)&&/[^\s\p{Cf}]/u.test(name),"Invalid title");return name}

function pointer(value){exactKeys(value,FIELDS);requireCondition(SHAPES.includes(value.shape),"Unsupported shape");for(const k of ["fill","outline"])requireCondition(Number.isInteger(value[k])&&value[k]>=-16777216&&value[k]<=-1,"Invalid opaque color");for(const [k,min,max] of [["size",16,64],["stroke",0,4],["opacity",.1,1],["x",0,.9900000095367432],["y",0,.9900000095367432]])requireCondition(typeof value[k]==="number"&&Number.isFinite(value[k])&&value[k]>=min&&value[k]<=max,"Invalid "+k);return Object.fromEntries(FIELDS.map(k=>[k,value[k]]))}

function imageBase64(value){if(value===null)return null;requireCondition(typeof value==="string"&&value.length>0&&value.length<=4*Math.ceil(MAX_IMAGE/3)&&value.length%4===0&&/^[A-Za-z0-9+/]+={0,2}$/.test(value),"Invalid image encoding");const pad=value.endsWith("==")?2:value.endsWith("=")?1:0;const bytes=value.length/4*3-pad;requireCondition(bytes>0&&bytes<=MAX_IMAGE,"Image exceeds community cap");if(pad){const last=ALPHABET.indexOf(value[value.length-pad-1]);requireCondition((last&(pad===2?15:3))===0,"Noncanonical image encoding")}return value}

function toCommunityDraft(profile,{ownerUid,slot,description="",category="other",timestamp}){exactKeys(profile,["format","version","name",...FIELDS,"image"]);requireCondition(profile.format==="pointify-profile"&&profile.version===1,"Unsupported profile");requireCondition(typeof ownerUid==="string"&&ownerUid.length>0&&ownerUid.length<=128&&!ownerUid.includes("/")&&/^(?:[1-9]|10)$/.test(slot)&&typeof slot==="string","Invalid identity");requireCondition(typeof description==="string"&&description.length<=280&&CATEGORIES.includes(category)&&timestamp!=null,"Invalid metadata");const encoded=imageBase64(profile.image);return {id:ownerUid+"_"+slot,metadata:{ownerUid,slot,title:title(profile.name),description,category,version:1,pointer:pointer(Object.fromEntries(FIELDS.map(k=>[k,profile[k]]))),hasImage:encoded!==null,status:"draft",rating:0,createdAt:timestamp,updatedAt:timestamp},imageBase64:encoded}}

function toPortableProfile(metadata,encoded){exactKeys(metadata,["ownerUid","slot","title","description","category","version","pointer","hasImage","status","rating","createdAt","updatedAt"]);requireCondition(metadata.version===1&&metadata.status==="published"&&typeof metadata.hasImage==="boolean"&&Number.isSafeInteger(metadata.rating)&&metadata.rating>=0,"Unavailable or unsupported design");const image=imageBase64(encoded);requireCondition(metadata.hasImage===(image!==null),"Image presence mismatch");return {format:"pointify-profile",version:1,name:title(metadata.title),...pointer(metadata.pointer),image}}

export { toCommunityDraft, toPortableProfile };
