"""Default-off Preview Expert public avatar selection; no uploaded/local bytes."""
import re
from hashlib import sha256
from datetime import datetime, timezone

from durable_publisher import active, date, utcnow, value
from expert_catalog import _exact_owner_item

from creator_portfolio_enrollment import (
    CreatorEnrollmentUnavailable, HANDLE, _owner,
)
from publication_gateway import (
    ID, Unavailable, _eligible_profile_avatar, _policy, _read,
)

COLLECTION = "expertPublicProfileAvatars"


def _selection_id(value):
    return type(value) is str and re.fullmatch(ID, value) is not None


def _identity(client, tx, uid):
    try:
        generation, name = _owner(client, tx, uid)
    except CreatorEnrollmentUnavailable:
        raise Unavailable() from None
    claim, = client.read(tx, ("handles", name[1:]), require_complete=True)
    if claim is None or claim.fields != {"uid": uid}:
        raise Unavailable()
    return generation, name


def _native_png(db, tx, uid, generation, publication, digest):
    public, = db.client.read(tx, ("expertV2PublicMedia", publication),
                             mask=["publicCreditGeneration"],
                             require_complete=True)
    if (public is None or public.fields.get("publicCreditGeneration") != generation
            or type(public.fields.get("publicCreditGeneration")) is not int):
        raise Unavailable()
    return _eligible_profile_avatar(db, tx, uid, publication, digest)


def _durable_png(db, tx, uid, generation, slot, digest, *, write=False):
    ident = f"{uid}_{slot}"
    client = db.client
    marker = sha256(uid.encode("ascii")).hexdigest()
    c, e, member, visibility, row, parent, child = client.read(
        tx, ("config", "community"), ("config", "expertMedia"), ("members", uid),
        ("communityAccountVisibility", marker), ("expertCatalog", ident),
        ("expertPublications", ident), ("expertPublications", ident, "media", "current"),
        require_complete=True,
    )
    config, expert = value(c), value(e)
    pilots = expert.get("pilotUids")
    if (config.get("enabled") is not True or config.get("publicReadEnabled") is not True
            or (write and config.get("writesEnabled") is not True)
            or expert.get("enabled") is not True or expert.get("publicReadEnabled") is not True
            or type(pilots) is not list or not 1 <= len(pilots) <= 10 or uid not in pilots
            or member is None or not active(member, utcnow())
            or (visibility is not None and value(visibility).get("state") != "visible")):
        raise Unavailable()
    media = value(child)
    if (_exact_owner_item(uid, ident, value(row), value(parent), media) is None
            or media.get("mime") != "image/png" or media.get("sha256") != digest):
        raise Unavailable()
    elapsed = date(media["validatedAt"]) - datetime(1970, 1, 1, tzinfo=timezone.utc)
    published_ms = (elapsed.days * 86400 + elapsed.seconds) * 1000 + elapsed.microseconds // 1000
    payload = media.get("payload")
    if (published_ms < generation or type(payload) is not bytes or not 1 <= len(payload) <= 262144
            or sha256(payload).hexdigest() != digest):
        raise Unavailable()
    return "image/png", payload


def _valid_locator(source, locator):
    return ((source == "native" and _selection_id(locator))
            or (source == "durable" and type(locator) is str and re.fullmatch(r"10|[1-9]", locator)))


def _exact_png(db, tx, uid, generation, source, locator, digest, *, write=False):
    if source == "native":
        if write:
            c, e = _read(db, ("config/community", "config/expertRecipeQueue"), tx, native_writer_uid=uid)
            _policy(c, e, uid, public=True, write=True)
        return _native_png(db, tx, uid, generation, locator, digest)
    return _durable_png(db, tx, uid, generation, locator, digest, write=write)


def select_avatar(db, uid, selection):
    """Only the verified auth principal may modify their own selection."""
    if (type(selection) is not dict or set(selection) != {"confirmed", "source", "locator", "sha256"}
            or selection["confirmed"] is not True):
        raise ValueError()
    source, locator, digest = selection["source"], selection["locator"], selection["sha256"]
    clear = source is None and locator is None and digest is None
    if not clear and not (_valid_locator(source, locator) and _selection_id(digest)):
        raise ValueError()
    client = db.client
    path = (COLLECTION, uid)

    def mutate(tx):
        generation, name = _identity(client, tx, uid)
        previous, = client.read(tx, path, require_complete=True)
        if clear:
            writes = [] if previous is None else [
                {"delete": client.path(path), "currentDocument": {"updateTime": previous.version}},
            ]
            return {"selected": False}, writes
        _exact_png(db, tx, uid, generation, source, locator, digest, write=True)
        value = {"schema": 1, "generation": generation, "source": source, "locator": locator, "sha256": digest}
        if previous is not None and previous.fields == value:
            return {"selected": True}, []
        write = client.write(path, value, exists=False) if previous is None else client.write(
            path, value, version=previous.version)
        return {"selected": True}, [write]

    return client.transact(mutate)


def public_avatar(db, handle):
    """Handle is a locator, never an authenticated owner hint or a media ID."""
    if type(handle) is not str or HANDLE.fullmatch(handle) is None:
        raise Unavailable()
    client = db.client

    def read(tx):
        claim, = client.read(tx, ("handles", handle), require_complete=True)
        if claim is None or set(claim.fields) != {"uid"}:
            raise Unavailable()
        uid = claim.fields["uid"]
        generation, name = _identity(client, tx, uid)
        if name != "@" + handle:
            raise Unavailable()
        selection, = client.read(tx, (COLLECTION, uid), require_complete=True)
        value = None if selection is None else selection.fields
        if (type(value) is not dict or set(value) != {"schema", "generation", "source", "locator", "sha256"}
                or type(value["schema"]) is not int or value["schema"] != 1
                or type(value["generation"]) is not int or value["generation"] != generation
                or not _valid_locator(value["source"], value["locator"]) or not _selection_id(value["sha256"])):
            raise Unavailable()
        return _exact_png(db, tx, uid, generation, value["source"], value["locator"], value["sha256"]), []

    return client.transact(read, read_only=True)


def review_durable_avatar(db, uid, slot):
    """Verified owner reviews exact canonical PNG, never a local file."""
    if not _valid_locator("durable", slot):
        raise Unavailable()

    def read(tx):
        generation, _ = _identity(db.client, tx, uid)
        child, = db.client.read(tx, ("expertPublications", f"{uid}_{slot}", "media", "current"),
                                mask=["sha256"], require_complete=True)
        digest = None if child is None else child.fields.get("sha256")
        if not _selection_id(digest):
            raise Unavailable()
        return _durable_png(db, tx, uid, generation, slot, digest), []

    return db.client.transact(read, read_only=True)
