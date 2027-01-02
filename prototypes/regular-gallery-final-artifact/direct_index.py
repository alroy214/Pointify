"""Private split index: exact document reads only, no collection list or raw UID.
Two hex digits per shard, sorted opaque IDs; no time-window eviction. Max 256 per
shard (65,536 at balanced capacity); reject an overfull shard instead of silently truncating.
"""
import re
from regular_firestore_contract import _hex,_version
from firebase_gallery_vector import Unavailable
INDEX='communityGalleryDirectIndex';ROOT=(INDEX,'root');CAPACITY=256;PAGE=8
PREFIX_RE=re.compile(r'[0-9a-f]{2}')

def _strict_list(row,key,check,cap):
    if row is None:return []
    f=row.fields;v=f.get(key)
    if (set(f)!={'schema',key} or type(f['schema']) is not int or f['schema']!=1 or not _version(row.version)
            or type(v) is not list or len(v)>cap or any(not check(x) for x in v) or v!=sorted(set(v))):
        raise Unavailable()
    return list(v)

def _root(row):return _strict_list(row,'shards',lambda x:type(x) is str and PREFIX_RE.fullmatch(x) is not None,256)
def _shard(row,prefix):return _strict_list(row,'ids',lambda x:_hex(x) and x.startswith(prefix),CAPACITY)
def _write(db,path,row,fields):return db.write(path,fields,exists=False) if row is None else db.write(path,fields,version=row.version)

def prepare_index(db,tx,stable,visible):
    if not _hex(stable) or type(visible) is not bool:raise Unavailable()
    prefix=stable[:2];path=(INDEX,prefix)
    root,shard=db.read(tx,ROOT,path,require_complete=True)
    buckets=_root(root);ids=_shard(shard,prefix)
    if bool(ids)!=(prefix in buckets):raise Unavailable()
    new_ids=sorted((set(ids)|{stable}) if visible else (set(ids)-{stable}))
    if len(new_ids)>CAPACITY:raise Unavailable()
    new_buckets=sorted((set(buckets)|{prefix}) if new_ids else (set(buckets)-{prefix}))
    writes=[]
    if new_ids!=ids:writes.append(_write(db,path,shard,{'schema':1,'ids':new_ids}))
    if new_buckets!=buckets:writes.append(_write(db,ROOT,root,{'schema':1,'shards':new_buckets}))
    return writes

def prepare_index_removals(db,tx,stables):
    """Atomically remove multiple opaque IDs in one transaction without duplicate ROOT/shard writes."""
    targets=sorted(set(stables))
    if not targets:return []
    if any(not _hex(x) for x in targets):raise Unavailable()
    by_prefix={}
    for x in targets:
        by_prefix.setdefault(x[:2],set()).add(x)
    prefixes=sorted(by_prefix)
    root,*shards=db.read(tx,ROOT,*((INDEX,p) for p in prefixes),require_complete=True)
    buckets=_root(root)
    new_buckets=set(buckets)
    writes=[]
    for p,shard in zip(prefixes,shards,strict=True):
        ids=_shard(shard,p)
        if bool(ids)!=(p in buckets):raise Unavailable()
        new_ids=sorted(set(ids)-by_prefix[p])
        if new_ids!=ids:
            writes.append(_write(db,(INDEX,p),shard,{'schema':1,'ids':new_ids}))
        if new_ids:
            new_buckets.add(p)
        else:
            new_buckets.discard(p)
    sorted_buckets=sorted(new_buckets)
    if sorted_buckets!=buckets:
        writes.append(_write(db,ROOT,root,{'schema':1,'shards':sorted_buckets}))
    return writes

def read_page_ids(db,tx,after=None):
    if after is not None and not _hex(after):raise Unavailable()
    (root,)=db.read(tx,ROOT,require_complete=True);buckets=_root(root)
    # A continuation must be a canonical currently indexed item. Never allow arbitrary private enumeration.
    if after is not None:
        prefix=after[:2]
        if prefix not in buckets:raise Unavailable()
        (row,)=db.read(tx,(INDEX,prefix),require_complete=True)
        if after not in _shard(row,prefix):raise Unavailable()
    observed=[]
    for prefix in buckets:
        if after is not None and prefix<after[:2]:continue
        (row,)=db.read(tx,(INDEX,prefix),require_complete=True);ids=_shard(row,prefix)
        if not ids:raise Unavailable()
        observed.extend(x for x in ids if after is None or x>after)
        if len(observed)>PAGE:break
    return observed[:PAGE],len(observed)>PAGE
