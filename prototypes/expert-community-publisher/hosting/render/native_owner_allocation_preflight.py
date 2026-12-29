"""Unmounted Preview-only owner allocation preflight, one explicitly reviewed native publish.

No deployment/configuration/credential changes. Uses the existing Preview read-deadline adapter,
server-side creator enrollment and protected GitHub OIDC verifier. Only exact configured alias,
exact candidate vector recipe digest and exact protected run are admitted; no UID/alias/recipe in
request. A successful response proves owner-bank metadata, complete ten-slot inventory, existing
head/operation and stable binding metadata, and unused recipe within this owner snapshot.
No public library assertion, actual device login, write lease or right to publish is implied.
The new native operation nonce is not generated until the first actual Publish of a committed draft
(signed2372 FirestoreCommunityRepository.publishReviewedDraft); only after that one Share can the
actual new head, operation receipt, source slot/incarnation be independently read and verified.
"""
from hashlib import sha256
from hmac import digest, compare_digest
import json
import math
import re
import struct
import jwt
from threading import Lock
from time import monotonic

from creator_portfolio_enrollment import ALIAS, PREFIX, resolve_creator_enrollment
from creator_portfolio_guest import _born
from firebase_gallery_catalog import timestamp
from firebase_gallery_vector import BOUNDS, KEYS, SHAPES
from firestore_server import Firestore, Timestamp, gallery_deadline_scope, gallery_read_deadline
from regular_firestore_contract import resolve_regular_links
from regular_final_contract import _version
from regular_gallery_github_library import CLAIMS, OWNER_ID, ENVIRONMENT
from regular_gallery_github_read import _BEARER, _FixedGithubKeys, _reply, _verify

ROUTE = '/api/expert/v2/gallery/native-owner-allocation-preflight'
AUDIENCE = 'urn:pointify:render:preview:native-owner-allocation-preflight:v1'
BRANCH = 'refs/heads/review/native-owner-allocation-preflight'
WORKFLOW = 'alroy214/Pointify/.github/workflows/review-native-owner-allocation-preflight.yml@' + BRANCH
REQUEST = b'{"schema":1,"purpose":"native-owner-allocation-preflight"}'
OWNER = '@pixel_otter_0260'
NATIVE_ENV = 'pointify-pixel-otter-once'
HEX = re.compile(r'[a-f0-9]{64}')
GIT = re.compile(r'[a-f0-9]{40}')
RUN = re.compile(r'[1-9][0-9]{0,18}')
UID = re.compile(r'[A-Za-z0-9_-]{1,128}')
STATUS = frozenset(('published','hidden','account_hidden','draft','withdrawn','deleted'))
BANK_FIELDS = ('schema','revision','accountCreatedAtMs','updatedAt')
DESIGN_FIELDS = ('ownerUid','slot','status','version','hasImage','pointer','createdAt')
HEAD_FIELDS = ('schema','operationId','committedAt')
OP_FIELDS = HEAD_FIELDS + ('designId','action')
STABLE_FIELDS = ('schema','designId','authGeneration','incarnation','operationId','sourceVersion','pngSha256','stableId')
SECONDS = 40


class Unavailable(RuntimeError):
    """Fixed failure only; private records and exceptions never leave the route."""


def need(ok):
    if not ok:
        raise Unavailable()


def matches(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def recipe_digest(pointer):
    """Exact reviewed native vector fields; float32 equality matches Android cursor controls.

    Treat representation-only int/double and signed-zero differences as identical, never let
    them give a duplicate recipe a new fingerprint. Do not include owner, title or slot.
    The reviewed candidate must be generated from readback of the actual planned native recipe.
    """
    need(type(pointer) is dict and pointer.keys() == KEYS and type(pointer['shape']) is str and pointer['shape'] in SHAPES)
    canonical = {'shape':pointer['shape']}
    for name in ('fill','outline'):
        value = pointer[name]
        need(type(value) is int and -16777216 <= value <= -1)
        canonical[name] = value
    for name,(lower,upper) in BOUNDS.items():
        value = pointer[name]
        need(type(value) in (int,float) and lower <= value <= upper and math.isfinite(value))
        canonical[name] = struct.pack('>f', float(value) if value else 0.0).hex()
    raw = json.dumps(canonical,sort_keys=True,separators=(',',':'),ensure_ascii=True).encode('ascii')
    return sha256(b'pointify-regular-native-recipe-v1\n'+raw).hexdigest()


def rows(db,tx,paths,fields):
    need(1 <= len(paths) <= 16 and len(set(paths)) == len(paths))
    result = db.read(tx,*paths,mask=list(fields),require_complete=True)
    need(type(result) is list and len(result) == len(paths))
    for row in result:
        if row is not None:
            need(_version(row.version) and type(row.fields) is dict and set(row.fields) <= set(fields))
    return result


def stable_key(design):
    return sha256(('pointify-regular-private-slot-v1\n'+design).encode('ascii')).hexdigest()


def metadata(row):
    return None if row is None else row.version


def read_owner_allocation(db, *, reviewed_alias, candidate_sha256):
    need(getattr(db,'prefix',None)==PREFIX and matches(reviewed_alias,ALIAS) and matches(candidate_sha256,HEX))
    def snapshot(tx):
        # Never enroll/guess a creator, never accept owner UID from a request. Resolve the pinned
        # alias using the existing server-side account generation + visibility/erasure fences.
        scope=resolve_creator_enrollment(db,tx,reviewed_alias)
        need(scope.alias==reviewed_alias and scope.public_name==OWNER and matches(scope.uid,UID)
             and type(scope.generation) is int and scope.generation>0 and type(scope.cursor_key) is bytes and len(scope.cursor_key)==32)
        uid=scope.uid
        cfg,=rows(db,tx,(('config','community'),),('enabled','publicReadEnabled','writesEnabled'))
        need(cfg is not None and all(cfg.fields.get(k) is True for k in ('enabled','publicReadEnabled','writesEnabled')))
        bank,=rows(db,tx,(('pointifyPrivateBackups',uid,'snapshots','named'),),BANK_FIELDS)
        # Mask excludes payload. Missing bank is an explicit blocker: native login must not initialize it.
        if bank is None:
            return {'schema':1,'ready':False,'bankExists':False},[]
        b=bank.fields
        need(set(b)==set(BANK_FIELDS) and type(b['schema']) is int and b['schema']==2
             and type(b['revision']) is int and b['revision']>=1 and type(b['accountCreatedAtMs']) is int
             and b['accountCreatedAtMs']==scope.generation and type(b['updatedAt']) is Timestamp)
        # All ten canonical owner slots (not a public-status query, no enumeration of other accounts).
        ids=tuple(uid+'_'+str(i) for i in range(1,11))
        sources=rows(db,tx,tuple(('designs',i) for i in ids),DESIGN_FIELDS)
        heads=rows(db,tx,tuple(('regularGalleryHeads',i) for i in ids),HEAD_FIELDS)
        stable=rows(db,tx,tuple(('regularGalleryStableSlots',stable_key(i)) for i in ids),STABLE_FIELDS)
        # Already existing head IDs are exact bounded pointers, not arbitrary operation enumeration.
        head_nonces=[]
        for head in heads:
            if head is not None:
                h=head.fields
                need(set(h)==set(HEAD_FIELDS) and type(h['schema']) is int and h['schema']==1
                     and matches(h['operationId'],HEX) and type(h['committedAt']) is Timestamp)
                head_nonces.append(h['operationId'])
        need(len(set(head_nonces))==len(head_nonces))
        ops={} if not head_nonces else dict(zip(head_nonces,rows(db,tx,tuple(('regularGalleryOperations',n) for n in head_nonces),OP_FIELDS),strict=True))
        occupied=free=pending=legacy=hidden=receipt_count=duplicates=0
        evidence=[]
        for slot,(ident,source,head,binding) in enumerate(zip(ids,sources,heads,stable,strict=True),1):
            # A genuinely available slot has no source, head OR stable marker. An orphan is not a free slot.
            if source is None:
                need(head is None and binding is None)
                free+=1
                evidence.append([slot,None,None,None,None])
                continue
            occupied+=1; fields=source.fields; status=fields.get('status')
            need(fields.get('ownerUid')==uid and fields.get('slot')==str(slot) and status in STATUS
                 and type(fields.get('version')) is int and fields['version']==1 and fields.get('hasImage') is False
                 and type(fields.get('createdAt')) is Timestamp and timestamp(fields['createdAt'].value)>=_born(scope))
            if status in ('hidden','account_hidden'): hidden+=1
            recipe=recipe_digest(fields.get('pointer')) # hidden/withdrawn/draft rows also count
            if compare_digest(recipe,candidate_sha256): duplicates+=1
            if head is None:
                need(binding is None) # Legacy/draft source occupied, but not a malformed stable-only binding.
                legacy+=1
            else:
                h=head.fields; op=ops.get(h['operationId'])
                need(op is not None and op.version==head.version and type(op.fields.get('schema')) is int
                     and op.fields==h|{'designId':ident,'action':'publish'})
                receipt_count+=1
                if binding is None:
                    pending+=1 # Existing unfinished publication still occupies its slot, never redrive here.
                else:
                    f=binding.fields
                    links=resolve_regular_links(ident,scope.generation,h['operationId'],head.version)
                    need(set(f)==set(STABLE_FIELDS) and type(f['schema']) is int and f['schema']==1
                         and f['designId']==ident and type(f['authGeneration']) is int and f['authGeneration']==scope.generation
                         and f['incarnation']==links.work.incarnation and f['operationId']==links.work.operation
                         and f['sourceVersion']==head.version and matches(f['pngSha256'],HEX) and matches(f['stableId'],HEX))
            evidence.append([slot,metadata(source),metadata(head),metadata(binding),recipe])
        need(occupied+free==10 and len(evidence)==10)
        # Keyed account-scoped witness includes hidden slot state without exposing UID, alias, pointer or versions.
        raw=json.dumps({'generation':scope.generation,'recipe':candidate_sha256,'slots':evidence},sort_keys=True,separators=(',',':')).encode('ascii')
        witness=digest(scope.cursor_key,b'pointify-native-allocation-snapshot-v1\n'+raw,'sha256').hex()
        return {'schema':1,'ready':free>0 and duplicates==0,'bankExists':True,'slotsChecked':10,
                'occupiedCount':occupied,'freeCount':free,'hiddenCount':hidden,'legacyCount':legacy,'pendingHeadCount':pending,
                'existingHeadReceiptCount':receipt_count,'recipeAbsent':duplicates==0,'candidateSha256':candidate_sha256,
                'slotSnapshotSha256':witness,'newOperationCheckDeferred':True},[]
    # Existing read deadline adapter also forbids commit/runQuery/write; only bounded exact document reads.
    return db.transact(snapshot,read_only=True)


def _verify_direct_owner(raw,jwks,required):
    # GitHub documents job_workflow_ref for jobs using reusable workflows. This is a direct
    # protected job, so the field may be omitted. If present it must exactly match; every
    # mandatory identity claim and this optional condition are checked by the signature verifier
    # against the SAME JWT. Unverified decoding is solely to choose an additional condition.
    if type(raw) is not str or len(raw)>8192:
        return False
    match=_BEARER.fullmatch(raw)
    if match is None:
        return False
    try:
        untrusted=jwt.decode(match[1],algorithms=['RS256'],options={'verify_signature':False})
        if 'job_workflow_ref' in untrusted:
            if untrusted['job_workflow_ref']!=WORKFLOW:
                return False
            required=required|{'job_workflow_ref':WORKFLOW}
    except Exception:
        return False
    return _verify(raw,jwks,audience=AUDIENCE,required=required,allow_github_x5t=True)


def make_preview_native_owner_allocation(preview_token_supplier, *, enabled=False, reviewed_alias=None,
                                         candidate_sha256=None, reviewed_run_sha=None, reviewed_run_id=None):
    """Factory only; default off. Existing protected native GitHub environment, exact new branch,
    purpose-specific audience and exact owner/run SHA/run ID. Requires explicit platform review of
    this branch in the existing native environment; OIDC read occurs before native secret injection.
    Exact current permissions already sufficient,
    current candidate review, and separate runtime deployment authorization. No new IAM or fallback.
    No request is retried by the caller; process-local guard prevents duplicates within a worker,
    NOT a persistent exactly-once record across process restarts (no write permitted).
    """
    active=(enabled is True and matches(reviewed_alias,ALIAS) and matches(candidate_sha256,HEX)
            and matches(reviewed_run_sha,GIT) and matches(reviewed_run_id,RUN) and callable(preview_token_supplier))
    # Existing repository/owner/host constraints; exact already protected native environment
    # parks this one run before OIDC. Only this purpose has native environment+sub, branch/workflow
    # and exact run pins; no inherited public inventory or native publication authority.
    required=CLAIMS|{'ref':BRANCH,'workflow_ref':WORKFLOW,'event_name':'push',
                     'environment':NATIVE_ENV,'sub':CLAIMS['sub'].removesuffix(':environment:'+ENVIRONMENT)+':environment:'+NATIVE_ENV,
                     'actor_id':OWNER_ID,'sha':reviewed_run_sha,'run_id':reviewed_run_id,'run_attempt':'1'}
    lock=Lock(); used=False
    jwks=_FixedGithubKeys() if active else None
    def app(env,start):
        nonlocal used
        if not active or env.get('PATH_INFO')!=ROUTE:
            return _reply(start,'404 Not Found',{'status':'not_found'})
        if not _verify_direct_owner(env.get('HTTP_AUTHORIZATION'),jwks,required):
            return _reply(start,'403 Forbidden',{'status':'forbidden'})
        try:
            need(env.get('REQUEST_METHOD')=='POST' and not env.get('QUERY_STRING') and env.get('CONTENT_TYPE')=='application/json'
                 and env.get('CONTENT_LENGTH')==str(len(REQUEST)) and env['wsgi.input'].read(len(REQUEST))==REQUEST)
        except Exception:
            return _reply(start,'400 Bad Request',{'status':'invalid_request'})
        with lock:
            if used: return _reply(start,'409 Conflict',{'status':'already_attempted'})
            used=True
        try:
            with gallery_deadline_scope(monotonic()+SECONDS):
                shared=gallery_read_deadline()
                need(shared is not None)
                # Exact existing Preview token supplier / non-catalog read adapter used by creator inventory.
                # No credentials obtained until authenticated exact run/body gate and no broader IAM request.
                db=Firestore('pointify-community-preview',oauth_token=lambda:preview_token_supplier()(),read_deadline=shared)
                report=read_owner_allocation(db,reviewed_alias=reviewed_alias,candidate_sha256=candidate_sha256)
            return _reply(start,'200 OK',report)
        except Exception:
            # Denied scoped metadata read, malformed or incomplete result is fatal. Never retry or widen role.
            return _reply(start,'503 Service Unavailable',{'status':'unavailable'})
    return app
