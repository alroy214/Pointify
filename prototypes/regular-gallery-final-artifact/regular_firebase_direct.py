"""Dormant direct-gallery admission. Private records, public revision number only.
No public route/Rules or deployment; call solely from verified owner finalization.
"""
from hashlib import sha256
from regular_firestore_contract import (
    _observe_regular_stable, _observe_regular_stable_retirement, _canonical_instant,
    _hex, _version, PREFIX, MAX_REGULAR_PROFILE_BYTES, DESIGN, _opaque,
)
from firebase_gallery_vector import Unavailable
from firestore_server import Timestamp, native_erasure_operation_path
from expert_media_ingest import MAX_BYTES
from regular_event_v2_adapter import generated_regular_title
from creator_portfolio_enrollment import resolve_existing_creator_enrollment_for_owner
from direct_index import prepare_index,ROOT
SIGNAL=('communityGalleryChangeSignal','latest')
ADMISSIONS='communityGalleryDirectAdmissions'
MAX_REVISION=2**53-1

def direct_public_id(stable,kind):
    if not _hex(stable) or kind not in ('regular','expert'):
        raise Unavailable()
    return sha256(('pointify-direct-public-id-v1\n'+kind+'\n'+stable).encode('ascii')).hexdigest()

def _required_revision(row):
    if row is None:
        return 0
    fields=row.fields
    n=fields.get('revision')
    if (set(fields)!={'schema','revision'} or type(fields['schema']) is not int or fields['schema']!=1
            or type(n) is not int or not 1<=n<=MAX_REVISION or not _version(row.version)):
        raise Unavailable()
    return n

def _admission(row, stable, kind):
    if row is None:
        return None
    p=row.fields
    expected={'schema','kind','stableId','publicId','sourceVersion','visibility'}
    if p.get('visibility')=='current':
        expected|={'pngSha256','profileSha256'}
    if (set(p)!=expected or type(p.get('schema')) is not int or p['schema']!=1
            or p.get('kind')!=kind or p.get('stableId')!=stable or p.get('publicId')!=direct_public_id(stable,kind) or p.get('visibility') not in ('current','retired')
            or not _version(row.version) or not _version(p.get('sourceVersion'))
            or any(not _hex(p[k]) for k in expected-{'schema','kind','stableId','sourceVersion','visibility'})):
        raise Unavailable()
    return p

def _new_row(stable,kind,source_version,observed,assets):
    if (not _hex(stable) or kind not in ('regular','expert') or not _version(source_version)
            or observed.get('stableId')!=stable or observed.get('visibility') not in ('current','retired')):
        raise Unavailable()
    desired={'schema':1,'kind':kind,'stableId':stable,'publicId':direct_public_id(stable,kind),'sourceVersion':source_version,'visibility':observed['visibility']}
    if desired['visibility']=='current':
        profile_limit=MAX_REGULAR_PROFILE_BYTES if kind=='regular' else 360000
        for k,limit in [('png',MAX_BYTES),('profile',profile_limit)]:
            digest=observed.get(k+'Sha256'); data=assets.get(k)
            if not _hex(digest) or type(data) is not bytes or not 0<len(data)<=limit or sha256(data).hexdigest()!=digest:
                raise Unavailable()
            desired[k+'Sha256']=digest
    elif assets:
        raise Unavailable()
    return desired

def _write(db,path,before,fields):
    return db.write(path,fields,exists=False) if before is None else db.write(path,fields,version=before.version)

def prepare_direct_admission(db,tx,stable,kind,source_version,observed,assets):
    """Only accepts fresh authoritative observations captured by the same transaction."""
    if getattr(db,'prefix',None)!=PREFIX:
        raise Unavailable()
    desired=_new_row(stable,kind,source_version,observed,assets)
    public_id=direct_public_id(stable,kind)
    path=(ADMISSIONS,public_id)
    old,signal,root=db.read(tx,path,SIGNAL,ROOT,require_complete=True)
    prior=_admission(old,stable,kind)
    revision=_required_revision(signal)
    # Shared monotonic signal invariant:
    # - Regular index ROOT can never exist without SIGNAL.
    # - However, SIGNAL may already exist (created by Expert first) while Regular ROOT is absent.
    if root is not None and signal is None:
        raise Unavailable()
    if prior is None and desired['visibility']=='retired':
        # An unseen retired marker must not create a public empty catalog or revision.
        if prepare_index(db,tx,public_id,False):raise Unavailable()
        return []
    if prior is not None:
        if signal is None or root is None:
            raise Unavailable()
        before=_canonical_instant(prior['sourceVersion']); now=_canonical_instant(source_version)
        # Monotonic revocation (current -> retired) at same instant is allowed when an external
        # erasure/visibility/config gate trips; retired -> current is ALWAYS forbidden.
        revoking_same_instant=(before==now and prior['visibility']=='current' and desired['visibility']=='retired')
        if (before>now or (before==now and prior!=desired and not revoking_same_instant)
                or (prior['visibility']=='retired' and desired['visibility']=='current')):
            raise Unavailable()
        if prior==desired or (prior['visibility']=='retired' and desired['visibility']=='retired'):
            if prepare_index(db,tx,public_id,desired['visibility']=='current'):
                raise Unavailable()
            return []
    if revision>=MAX_REVISION:raise Unavailable()
    return [_write(db,path,old,desired),_write(db,SIGNAL,signal,{'schema':1,'revision':revision+1})]+prepare_index(db,tx,public_id,desired['visibility']=='current')

def _regular_public_row(db,tx,stable,observed,assets):
    if observed.get('visibility')!='current':
        raise Unavailable()
    (reverse,)=db.read(tx,('regularGalleryStableReverse',stable),require_complete=True)
    if reverse is None or not _hex(reverse.fields.get('bindingKey')):
        raise Unavailable()
    key=reverse.fields['bindingKey']
    (binding,)=db.read(tx,('regularGalleryStableSlots',key),require_complete=True)
    if binding is None or binding.version!=reverse.version or binding.fields.get('stableId')!=stable:
        raise Unavailable()
    design=binding.fields.get('designId')
    match=DESIGN.fullmatch(design) if type(design) is str else None
    if not match or _opaque('pointify-regular-private-slot-v1',design)!=key:
        raise Unavailable()
    scope=resolve_existing_creator_enrollment_for_owner(db,tx,match[1])
    if scope.uid!=match[1] or scope.generation!=binding.fields.get('authGeneration'):
        raise Unavailable()
    # Match the existing GitHub publication naming policy, not arbitrary private design titles.
    title=generated_regular_title(assets['profile'],observed['profileSha256'])
    return {'id':direct_public_id(stable,'regular'),'kind':'regular','title':title,'creator':scope.public_name,
            'pngSha256':observed['pngSha256'],'profileSha256':observed['profileSha256']}

def publish_regular_direct(db,stable,*,enabled=False,expected_visibility=None,expected_source_version=None,expected_operation=None,require_web_projection=False):
    """A retry-safe post-finalization admission. Accepted only after the commit succeeds."""
    if (enabled is not True or type(require_web_projection) is not bool or getattr(db,'prefix',None)!=PREFIX or not _hex(stable)
            or expected_visibility not in (None,'current','retired')
            or (expected_source_version is not None and not _version(expected_source_version))
            or (expected_operation is not None and not _hex(expected_operation))):
        return 'pending'
    def apply(tx):
        try:
            observed,assets,version=_observe_regular_stable(db,tx,stable,with_assets=True,with_descriptor=False)
        except Unavailable:
            # Strict retirement-only fallback when an erasure/visibility/config gate is tripped.
            observed,assets,version=_observe_regular_stable_retirement(db,tx,stable)
        if expected_visibility is not None and observed.get('visibility')!=expected_visibility:raise Unavailable()
        if observed.get('visibility') == 'retired' and not _terminal_regular_erasure(db, tx, stable):
            return 'pending', []
        if expected_source_version is not None and _canonical_instant(version)!=_canonical_instant(expected_source_version):raise Unavailable()
        if expected_operation is not None:
            from regular_content_replacement import HEADS,WAKE
            head,wake=db.read(tx,(HEADS,stable),(WAKE,expected_operation),require_complete=True)
            if (head is None or wake is None or head.fields.get('operationId')!=expected_operation or wake.fields!=head.fields
                    or wake.version!=head.version or _canonical_instant(head.version)!=_canonical_instant(version)):
                raise Unavailable()
        if require_web_projection and observed.get('visibility')=='current':
            from regular_web_projection import FEATURE, READ_READY
            (config,) = db.read(tx,('config','community'),require_complete=True)
            # The web sender must not acknowledge a private-only catalog admission.
            # Only turn on these trusted flags after independent real Rules/readback proof.
            if config is None or any(config.fields.get(k) is not True for k in
                    (FEATURE, READ_READY, 'enabled', 'publicReadEnabled', 'writesEnabled')):
                raise Unavailable()
        verified = _regular_public_row(db,tx,stable,observed,assets) if observed.get('visibility')=='current' else None
        admission = prepare_direct_admission(db,tx,stable,'regular',version,observed,assets)
        from regular_web_projection import prepare_regular_web_projection
        materialized = prepare_regular_web_projection(db,tx,stable,direct_public_id(stable,'regular'),observed,assets,version,verified)
        if materialized and not admission:
            # Safe migration or forced retirement of previously materialized bytes.
            (signal,) = db.read(tx,SIGNAL,require_complete=True)
            revision = _required_revision(signal)
            if signal is None or revision >= MAX_REVISION:
                raise Unavailable()
            admission = [_write(db,SIGNAL,signal,{'schema':1,'revision':revision+1})]
        return 'accepted',admission+materialized
    try:
        return db.transact(apply)
    except Exception:
        return 'pending'


def prepare_shared_signal_bump(db, tx, *, create_if_absent=True):
    """Monotonically bump shared communityGalleryChangeSignal/latest inside the active transaction."""
    if getattr(db, 'prefix', None) != PREFIX:
        raise Unavailable()
    (signal,) = db.read(tx, SIGNAL, require_complete=True)
    if signal is None:
        if not create_if_absent:
            return []
        return [db.write(SIGNAL, {'schema': 1, 'revision': 1}, exists=False)]
    revision = _required_revision(signal)
    if revision >= MAX_REVISION:
        raise Unavailable()
    return [db.write(SIGNAL, {'schema': 1, 'revision': revision + 1}, version=signal.version)]


def _exact_regular_slot_owner(db, tx, uid, slot, row):
    """Prove stable identity from canonical slot, paired reverse and generation."""
    design = f'{uid}_{slot}'
    key = _opaque('pointify-regular-private-slot-v1', design)
    if row is None:
        return None
    fields = row.fields
    stable = fields.get('stableId')
    if (fields.get('schema') != 1 or type(fields.get('schema')) is not int
            or fields.get('designId') != design or not _hex(stable)
            or type(fields.get('authGeneration')) is not int or fields['authGeneration'] <= 0
            or not _version(row.version) or not _version(fields.get('sourceVersion'))):
        raise Unavailable()
    reverse, generation = db.read(tx, ('regularGalleryStableReverse', stable),
                                  ('communityAccountErasureAccountGenerations', uid), require_complete=True)
    if (reverse is None or reverse.version != row.version
            or reverse.fields != {'schema': 1, 'bindingKey': key}
            or generation is None or generation.fields.get('createdAtMs') != fields['authGeneration']):
        raise Unavailable()
    return stable, fields['authGeneration']


def exact_owner_erasure_consent(db, tx, uid, generation):
    """Validate actual paired native operation/receipt, never a preparation fence.

    Original deployed requested schema (six fields) and later preparing/frozen
    requested schemas are accepted only for the same generation and exact receipt.
    Ambiguous coexistence, missing receipt and unknown fields fail closed.
    """
    if type(generation) is not int or generation <= 0:
        raise Unavailable()
    collection, key = native_erasure_operation_path(uid)
    paths = tuple(dict.fromkeys(((collection, key), (collection, key.upper()))))
    rows = db.read(tx, *paths, require_complete=True)
    present = [row for row in rows if row is not None]
    if not present:
        return False
    if len(present) != 1:
        raise Unavailable()
    op = present[0]
    f = op.fields
    base = {'schema','uid','createdAtMs','clientReceipt','state','requestedAt'}
    expanded = base | {'v2FreezeRevision','inventoryRevision'}
    when = f.get('requestedAt')
    if (type(f.get('schema')) is not int or f['schema'] != 1
            or f.get('uid') != uid or type(f.get('createdAtMs')) is not int
            or f['createdAtMs'] != generation or not _hex(f.get('clientReceipt'))
            or type(when) is not Timestamp or not _version(when.value)
            or not _version(op.version)):
        raise Unavailable()
    state = f.get('state')
    if ((state == 'preparing' and set(f) != base)
            or (state == 'requested' and set(f) not in (base,expanded))
            or state not in ('preparing','requested')
            or (set(f) == expanded and not all(_hex(f[x]) for x in expanded-base))):
        raise Unavailable()
    seconds,nanos = _canonical_instant(when.value)
    if seconds*1000+nanos//1000000 < generation or _canonical_instant(when.value)>_canonical_instant(op.version):
        raise Unavailable()
    (receipt,) = db.read(tx, ('communityAccountErasureClientReceipts',f['clientReceipt']), require_complete=True)
    if (receipt is None or receipt.fields not in ({'state':'in_process'},{'state':'verified_deleted'})
            or not _version(receipt.version)
            or _canonical_instant(receipt.version)<_canonical_instant(when.value)
            or (state == 'preparing' and _canonical_instant(receipt.version)<_canonical_instant(op.version))):
        raise Unavailable()
    return True


def _terminal_regular_erasure(db, tx, stable):
    """Account/config visibility alone is reversible. Only exact erasure intake is terminal."""
    (reverse,) = db.read(tx, ('regularGalleryStableReverse', stable), require_complete=True)
    if reverse is None or not _hex(reverse.fields.get('bindingKey')):
        raise Unavailable()
    (row,) = db.read(tx, ('regularGalleryStableSlots', reverse.fields['bindingKey']), require_complete=True)
    design = row.fields.get('designId') if row is not None else None
    match = DESIGN.fullmatch(design) if type(design) is str else None
    if not match or _exact_regular_slot_owner(db, tx, match[1], int(match[2]), row)[0] != stable:
        raise Unavailable()
    uid, slot = match.groups()
    generation = row.fields['authGeneration']
    (source,) = db.read(tx, ('designs', design), require_complete=True)
    if source is not None and (source.fields.get('ownerUid') != uid or source.fields.get('slot') != slot):
        raise Unavailable()
    return exact_owner_erasure_consent(db, tx, uid, generation)


def prepare_owner_regular_retirements(db, tx, uid, *, slots=range(1, 11)):
    """Terminal retirement only; validate EVERY exact owner mapping before writes."""
    if getattr(db, 'prefix', None) != PREFIX or type(uid) is not str or not uid:
        raise Unavailable()
    from direct_index import prepare_index_removals
    from regular_web_projection import ASSETS as WEB_ASSETS, BINDINGS as WEB_BINDINGS, PUBLIC_KEYS, BINDING_KEYS
    slots = tuple(slots)
    if not slots or len(set(slots)) != len(slots) or any(type(x) is not int or not 1 <= x <= 10 for x in slots):
        raise Unavailable()
    paths = tuple(('regularGalleryStableSlots', _opaque('pointify-regular-private-slot-v1', f'{uid}_{slot}'))
                  for slot in slots)
    rows = db.read(tx, *paths, require_complete=True)
    owned = []
    for slot, row in zip(slots, rows, strict=True):
        proof = _exact_regular_slot_owner(db, tx, uid, slot, row)
        if proof is not None:
            owned.append((slot, *proof))
    if not owned:
        return [], 0
    stables = [x[1] for x in owned]
    if len(set(stables)) != len(stables):
        raise Unavailable()
    public_ids = [direct_public_id(s, 'regular') for s in stables]
    # Each exact slot may hold a 256 KiB PNG; keep bounded response size.
    fetched = [row for pid in public_ids for row in db.read(
        tx, (ADMISSIONS, pid), (WEB_ASSETS, pid), (WEB_BINDINGS, pid), require_complete=True)]
    writes, index_removals = [], []
    retired_count = 0
    for idx, ((slot, stable, generation), pid) in enumerate(zip(owned, public_ids, strict=True)):
        adm_row, web_row, bind_row = fetched[3 * idx : 3 * idx + 3]
        prior = _admission(adm_row, stable, 'regular')
        tomb = {'schema': 1, 'id': pid, 'state': 'retired'}
        if (web_row is None) != (bind_row is None):
            raise Unavailable()
        if web_row is not None:
            if web_row.version != bind_row.version or prior is None:
                raise Unavailable()
            if web_row.fields == tomb or bind_row.fields == tomb:
                if web_row.fields != tomb or bind_row.fields != tomb or prior['visibility'] != 'retired':
                    raise Unavailable()
            else:
                a, b = web_row.fields, bind_row.fields
                source = b.get('sourceData')
                if (set(a) != PUBLIC_KEYS or set(b) != BINDING_KEYS or a.get('id') != pid
                        or b.get('id') != pid or b.get('stableId') != stable or b.get('uid') != uid
                        or b.get('slot') != str(slot) or b.get('generation') != generation
                        or type(source) is not dict or source.get('ownerUid') != uid
                        or source.get('slot') != str(slot) or prior['visibility'] != 'current'
                        or b.get('sourceVersion') != prior['sourceVersion']
                        or any(type(a.get(k)) is not bytes or not 1<=len(a[k])<=limit or sha256(a[k]).hexdigest() != a.get(k+'Sha256')
                               or a.get(k+'Sha256') != b.get(k+'Sha256')
                               or a.get(k+'Sha256') != prior.get(k+'Sha256') for k,limit in (('png',MAX_BYTES),('profile',MAX_REGULAR_PROFILE_BYTES)))):
                    raise Unavailable()
        if prior is None or prior['visibility'] == 'retired':
            continue
        retired_adm = {'schema': 1, 'kind': 'regular', 'stableId': stable, 'publicId': pid,
                       'sourceVersion': prior['sourceVersion'], 'visibility': 'retired'}
        writes.append(_write(db, (ADMISSIONS, pid), adm_row, retired_adm))
        index_removals.append(pid)
        if web_row is not None:
            writes.extend((_write(db, (WEB_ASSETS, pid), web_row, tomb),
                           _write(db, (WEB_BINDINGS, pid), bind_row, tomb)))
        retired_count += 1
    if index_removals:
        writes.extend(prepare_index_removals(db, tx, index_removals))
    return writes, retired_count


def retire_regular_direct(db, stable, *, enabled=False):
    """Trusted terminal erasure; visibility/config toggles leave admission intact."""
    return publish_regular_direct(
        db, stable, enabled=enabled, expected_visibility='retired', require_web_projection=True,
    )

def read_exact_regular_admission(db,tx,stable):
    """Private proof seam. Retired/missing/mismatched current evidence never authorizes bytes."""
    if not _hex(stable) or getattr(db,'prefix',None)!=PREFIX:
        raise Unavailable()
    observed,assets,version=_observe_regular_stable(db,tx,stable,with_assets=True,with_descriptor=True)
    (row,)=db.read(tx,(ADMISSIONS,direct_public_id(stable,'regular')),require_complete=True)
    prior=_admission(row,stable,'regular')
    desired=_new_row(stable,'regular',version,observed,assets if observed['visibility']=='current' else {})
    if observed['visibility']!='current' or prior!=desired:
        raise Unavailable()
    return _regular_public_row(db,tx,stable,observed,assets),assets,version
