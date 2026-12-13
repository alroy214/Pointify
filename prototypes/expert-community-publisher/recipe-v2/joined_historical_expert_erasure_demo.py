"""Dispose of version-pinned V1 Expert publication and stage leaves, emulator only."""
import re

from account_erasure import Phase, Rejected
from firestore_server import STAMP, Timestamp
from vector_erasure_inventory import _query

_PUBLIC="expertPublications"
_CATALOG="expertCatalog"
_STAGES="expertStages"
_LOCKS="expertStageLocks"
_ROOTS=(_PUBLIC,_CATALOG,_STAGES,_LOCKS)
_UID=re.compile(r"[A-Za-z0-9_-]{1,128}")
_PUBLIC_ID=re.compile(r"([A-Za-z0-9_-]{1,128})_([1-9]|10)")
_HEX=re.compile(r"[a-f0-9]{64}")
_CAP=32


def _stamp(value):
    return type(value) is Timestamp and STAMP.fullmatch(value.value) is not None


def _children(db,path,allowed=()):
    result=db.request("POST","/"+"/".join(path)+":listCollectionIds",{"pageSize":2})
    names=result.get("collectionIds",[]) if type(result) is dict else None
    if (type(names) is not list or result.get("nextPageToken")
            or any(type(name) is not str or name not in allowed for name in names)):
        raise Rejected("unknown V1 descendant collection")


def visit_historical(worker,lease,*,remove):
    phase=Phase.PROFILE_HANDLES if remove else Phase.VERIFY
    if lease.progress.phase is not phase or lease.progress.cursor is not None or not worker._fence(lease):
        raise Rejected("historical writer evidence unavailable")
    uid=lease.owner_uid
    db=worker.db
    design_ids=tuple(f"{uid}_{slot}" for slot in range(1,11))
    parents=tuple((_PUBLIC,ident) for ident in design_ids)
    ownlock=(_LOCKS,uid)

    def inspect(tx):
        worker.expert._bound(tx,lease)
        matches={}
        for collection in _ROOTS:
            owner_fields=() if collection==_LOCKS else ("ownerUid",)
            entries=_query(db,tx,collection,limit=_CAP+1,fields=("__name__",*owner_fields))
            if len(entries)>_CAP:
                raise Rejected("V1 inventory outside disposable bound")
            for path,data in entries:
                if len(path)!=2 or path[0]!=collection:
                    raise Rejected("unknown V1 document layout")
                ident=path[1]
                owner=data.get("ownerUid") if collection!=_LOCKS else ident
                if type(owner) is not str or _UID.fullmatch(owner) is None:
                    raise Rejected("V1 ownership absent")
                if collection in (_PUBLIC,_CATALOG):
                    match=_PUBLIC_ID.fullmatch(ident)
                    if match is None or match[1]!=owner:
                        raise Rejected("V1 publication owner mismatch")
                if collection==_STAGES and _HEX.fullmatch(ident) is None:
                    raise Rejected("V1 stage identity unknown")
                if owner==uid:
                    matches[path]=True

        victims={}
        for ident in design_ids:
            pub=(_PUBLIC,ident)
            child=(*pub,"media","current")
            cat=(_CATALOG,ident)
            p,c=db.read(tx,pub,cat,mask=["ownerUid","slot","status","mime"])
            [media]=db.read(tx,child,mask=["schema","mime","sha256"])
            q=db.request("POST","/"+"/".join(pub)+":runQuery",{"transaction":tx,
                "structuredQuery":{"from":[{"collectionId":"media"}],"limit":2,
                "select":{"fields":[{"fieldPath":"__name__"}]}}})
            ids=[item["document"]["name"] for item in q if "document" in item] if type(q) is list else None
            if ids!=([db.path(child)] if media is not None else []):
                raise Rejected("unknown V1 media slot")
            if (p is None)!=(pub not in matches) or (c is None)!=(cat not in matches):
                raise Rejected("V1 catalog snapshot disagreement")
            if p is None:
                if c is not None or media is not None:
                    raise Rejected("orphan V1 publication")
                continue
            if (p.fields.get("ownerUid")!=uid or p.fields.get("slot")!=ident.rsplit("_",1)[-1]
                    or p.fields.get("status") not in ("published","hidden")):
                raise Rejected("V1 publication shape changed")
            if p.fields["status"]=="hidden":
                if c is not None or media is not None:
                    raise Rejected("hidden V1 publication has unresolved media")
            elif (c is None or media is None or c.fields.get("ownerUid")!=uid
                  or c.fields.get("status")!="published" or media.fields.get("schema")!=1
                  or c.fields.get("mime") not in ("image/png","image/gif")
                  or media.fields.get("mime")!=c.fields["mime"]
                  or not _HEX.fullmatch(media.fields.get("sha256",""))):
                raise Rejected("unreconciled V1 public media")
            for path,record in ((pub,p),(cat,c),(child,media)):
                if record is not None:
                    victims[path]=record.version

        stages={}
        stage_paths=tuple(path for path in matches if path[0]==_STAGES)
        if stage_paths:
            rows=db.read(tx,*stage_paths,mask=["ownerUid","slot","state","expiresAt","publishedSha256"])
            for path,r in zip(stage_paths,rows,strict=True):
                if (r is None or r.fields.get("ownerUid")!=uid
                        or type(r.fields.get("slot")) is not int or not 1<=r.fields["slot"]<=10
                        or r.fields.get("state") not in ("pending","consumed")
                        or not _stamp(r.fields.get("expiresAt"))):
                    raise Rejected("unknown V1 review state")
                if r.fields["state"]=="consumed" and not _HEX.fullmatch(r.fields.get("publishedSha256","")):
                    raise Rejected("V1 published review mismatch")
                stages[path[1]]=r.fields["state"]
                victims[path]=r.version

        [lock]=db.read(tx,ownlock)
        if (lock is None)!=(ownlock not in matches):
            raise Rejected("V1 lock inventory mismatch")
        if lock is not None:
            f=lock.fields
            ticket=f.get("ticket","")
            if (f.keys()!={"ticket","state","expiresAt"} or not _HEX.fullmatch(ticket)
                    or f.get("state") not in ("rendering","pending") or not _stamp(f.get("expiresAt"))
                    or (f["state"]=="pending" and stages.get(ticket)!="pending")
                    or (f["state"]=="rendering" and ticket in stages)):
                raise Rejected("unknown V1 lock proof")
            victims[ownlock]=lock.version
        if len(victims)>_CAP or any(not STAMP.fullmatch(version) for version in victims.values()):
            raise Rejected("V1 evidence outside mutation bound")
        return tuple(sorted(victims.items()))

    captured=db.transact(lambda tx:(inspect(tx),[]),read_only=True)
    for pub in parents:
        _children(db,pub,("media",) if any(p==(*pub,"media","current") for p,_ in captured) else ())
        _children(db,(*pub,"media","current"))
    for path in ((*ownlock,),*tuple((_CATALOG,ident) for ident in design_ids),
                 *(p for p,_ in captured if p[0]==_STAGES)):
        _children(db,path)
    if not worker._fence(lease):
        raise Rejected("V1 writer no longer fenced")
    if not remove:
        return not captured and not db.transact(lambda tx:(inspect(tx),[]),read_only=True)

    def apply(tx):
        if inspect(tx)!=captured:
            raise Rejected("V1 evidence changed before commit")
        return len(captured),[
            {"delete":db.path(path),"currentDocument":{"updateTime":version}} for path,version in captured]
    return db.transact(apply)
