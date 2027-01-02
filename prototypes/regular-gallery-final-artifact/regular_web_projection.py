"""Staged Firestore-only Regular web projection.

No public rules in this candidate. Never enable the explicit feature flag
before the current native hide/erase/generation and global-read gate can all
be enforced in Firestore's independent single-read access-call budget.
No client input, public route, credential, or reconstruction.
"""
from hashlib import sha256
import re
from firebase_gallery_vector import Unavailable
from regular_firestore_contract import DESIGN, PREFIX, MAX_REGULAR_PROFILE_BYTES, _hex, _version, _opaque
from regular_event_v2_adapter import generated_regular_title
from creator_portfolio_enrollment import resolve_existing_creator_enrollment_for_owner
from expert_media_ingest import MAX_BYTES

ASSETS = 'communityGalleryRegularWebAssets'
BINDINGS = 'communityGalleryRegularWebBindings'
FEATURE = 'regularWebProjectionEnabled'
READ_READY = 'regularWebReadRulesReady'
PNG = b'\x89PNG\r\n\x1a\n'
ALIAS = re.compile(r'[a-f0-9]{32}')
PUBLIC_KEYS = {'schema','id','kind','title','creator','creatorAlias','png','pngSha256','profile','profileSha256'}
BINDING_KEYS = {
    'schema','id','stableId','uid','slot','generation','sourceVersion','sourceData',
    'pngSha256','profileSha256','vectorMarker','ownerMarker','expertMarker',
}
TOMBSTONE_KEYS = {'schema','id','state'}
def _write(db,path,old,data):
    if old is not None and old.fields == data:
        return []
    return [db.write(path,data,exists=False)] if old is None else [db.write(path,data,version=old.version)]
def _validate_prior(row,expected,identifier,other):
    if row is None:
        if other is not None:
            raise Unavailable()
        return
    if other is None or row.version != other.version or not _version(row.version):
        raise Unavailable()
    f=row.fields
    if type(f.get('schema')) is not int or f['schema']!=1 or f.get('id')!=identifier:
        raise Unavailable()
    if set(f)==TOMBSTONE_KEYS:
        if f.get('state')!='retired' or other.fields!=f:
            raise Unavailable()
    elif set(f)!=expected:
        raise Unavailable()
def _public_pair(db,tx,stable,identifier,observed,assets,source_version,verified):
    (reverse,)=db.read(tx,('regularGalleryStableReverse',stable),require_complete=True)
    if reverse is None or not _hex(reverse.fields.get('bindingKey')):
        raise Unavailable()
    key=reverse.fields['bindingKey']
    (slot_binding,)=db.read(tx,('regularGalleryStableSlots',key),require_complete=True)
    if slot_binding is None or slot_binding.version!=reverse.version:
        raise Unavailable()
    b=slot_binding.fields
    design=b.get('designId')
    match=DESIGN.fullmatch(design) if isinstance(design,str) else None
    if not match or b.get('stableId')!=stable or _opaque('pointify-regular-private-slot-v1',design)!=key:
        raise Unavailable()
    uid,slot=match.groups()
    scope=resolve_existing_creator_enrollment_for_owner(db,tx,uid)
    if scope.uid!=uid or scope.generation!=b.get('authGeneration') or not ALIAS.fullmatch(scope.alias):
        raise Unavailable()
    owner_key=sha256(uid.encode('ascii')).hexdigest()
    source,vec_marker,own_marker,exp_marker=db.read(
        tx,
        ('designs',design),
        ('communityVectorAccountVisibility',uid),
        ('communityVectorOwnerVisibility',uid),
        ('communityAccountVisibility',owner_key),
        require_complete=True,
    )
    if (source is None or source.version!=source_version or source.fields.get('ownerUid')!=uid
            or source.fields.get('slot')!=slot or type(source.fields.get('version')) is not int
            or source.fields.get('version')!=1 or source.fields.get('status')!='published'
            or source.fields.get('hasImage') is not False or 'ownerManualHide' in source.fields
            or 'accountVisibilityHold' in source.fields):
        raise Unavailable()
    if any(m is not None and m.fields.get('state')!='visible' for m in (vec_marker,own_marker,exp_marker)):
        raise Unavailable()
    png,profile=assets.get('png'),assets.get('profile')
    if (type(png) is not bytes or not 33<=len(png)<=MAX_BYTES or not png.startswith(PNG)
            or type(profile) is not bytes or not 1<=len(profile)<=MAX_REGULAR_PROFILE_BYTES):
        raise Unavailable()
    png_sha,profile_sha=sha256(png).hexdigest(),sha256(profile).hexdigest()
    title=generated_regular_title(profile,profile_sha)
    if (verified.get('id')!=identifier or verified.get('kind')!='regular' or verified.get('creator')!=scope.public_name
            or verified.get('title')!=title or png_sha!=observed.get('pngSha256')
            or profile_sha!=observed.get('profileSha256') or verified.get('pngSha256')!=png_sha
            or verified.get('profileSha256')!=profile_sha):
        raise Unavailable()
    # Exact canonical profile validator above rejects unknown keys or names.
    # Snapshot private source fields and visibility marker presence bits in the
    # private binding so Rules evaluates all 8 gates inside the 10-read budget.
    return ({'schema':1,'id':identifier,'kind':'regular','title':title,'creator':scope.public_name,
             'creatorAlias':scope.alias,'png':png,'pngSha256':png_sha,'profile':profile,'profileSha256':profile_sha},
            {'schema':1,'id':identifier,'stableId':stable,'uid':uid,'slot':slot,'generation':scope.generation,
             'sourceVersion':source_version,'sourceData':source.fields,'pngSha256':png_sha,'profileSha256':profile_sha,
             'vectorMarker':vec_marker is not None,'ownerMarker':own_marker is not None,'expertMarker':exp_marker is not None})
def prepare_regular_web_projection(db,tx,stable,identifier,observed,assets,source_version,verified):
    """Returns writes for the same exact admission transaction, never commits independently."""
    if getattr(db,'prefix',None)!=PREFIX or not _hex(stable) or not _hex(identifier) or not _version(source_version):
        raise Unavailable()
    (config,)=db.read(tx,('config','community'),require_complete=True)
    if observed.get('visibility') != 'retired':
        if config is None or config.fields.get(FEATURE) is not True:
            return []
        if any(config.fields.get(x) is not True for x in ('enabled','publicReadEnabled','writesEnabled')):
            raise Unavailable()
    # Retirement must remove existing materialized bytes even when new admission is off.
    a,p=(ASSETS,identifier),(BINDINGS,identifier)
    old_asset,old_binding=db.read(tx,a,p,require_complete=True)
    _validate_prior(old_asset,PUBLIC_KEYS,identifier,old_binding)
    _validate_prior(old_binding,BINDING_KEYS,identifier,old_asset)
    if old_asset is not None and old_asset.fields.get('state') != 'retired':
        arow,brow=old_asset.fields,old_binding.fields
        if (brow.get('stableId') != stable or not _version(brow.get('sourceVersion'))
                or not isinstance(brow.get('sourceData'),dict) or arow.get('kind')!='regular'
                or type(arow.get('png')) is not bytes or type(arow.get('profile')) is not bytes
                or arow.get('pngSha256')!=sha256(arow['png']).hexdigest()
                or arow.get('profileSha256')!=sha256(arow['profile']).hexdigest()
                or any(arow.get(k)!=brow.get(k) for k in ('pngSha256','profileSha256'))
                or any(type(brow.get(k)) is not bool for k in ('vectorMarker','ownerMarker','expertMarker'))):
            raise Unavailable()
    if observed.get('visibility')=='retired':
        if assets or verified is not None:raise Unavailable()
        if old_asset is None:return []
        tombstone={'schema':1,'id':identifier,'state':'retired'}
        return _write(db,a,old_asset,tombstone)+_write(db,p,old_binding,tombstone)
    if observed.get('visibility')!='current' or verified is None:
        raise Unavailable()
    asset,binding=_public_pair(db,tx,stable,identifier,observed,assets,source_version,verified)
    if old_asset is not None and old_asset.fields.get('state')=='retired':
        raise Unavailable()
    # Paired writes even when only one field changed, maintain exact same commit version.
    if old_asset is not None and old_asset.fields==asset and old_binding.fields==binding:
        return []
    return [db.write(a,asset,exists=False),db.write(p,binding,exists=False)] if old_asset is None else [
        db.write(a,asset,version=old_asset.version),db.write(p,binding,version=old_binding.version)]
