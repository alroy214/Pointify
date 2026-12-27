"""Reviewed Preview Expert image repair; dry-run by default, no public route."""
from datetime import datetime, timezone
from hashlib import sha256

from firebase_gallery_artifacts import _expert_png
from firebase_gallery_attribution import DIGEST, JOB_ID, UID, is_match
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_gallery_sources import PREFIX
from firestore_server import Timestamp, decode_fields, native_erasure_operation_path

SOURCE = 'expertV2PublicMedia'
CONFIG = ('config', 'communityGallery')
MAX_SOURCES = 250
MAX_WRITES = 200


def _exact_docs(db, tx, collection, field, value, limit=2, mask=None):
    query = {'from': [{'collectionId': collection}], 'where': {'fieldFilter': {
        'field': {'fieldPath': field}, 'op': 'EQUAL', 'value': {'stringValue': value}}}, 'limit': limit}
    if mask is not None:
        query['select'] = {'fields': [{'fieldPath': item} for item in mask]}
    rows = db.request('POST', ':runQuery', {'transaction': tx, 'structuredQuery': query})
    if type(rows) is not list or not rows or len(rows) > limit + 1:
        raise Unavailable()
    docs = {}
    for index, row in enumerate(rows):
        if type(row) is not dict or not row.get('readTime'):
            raise Unavailable()
        if 'document' not in row:
            if index != len(rows) - 1:
                raise Unavailable()
            continue
        doc = row['document']
        name = doc.get('name')
        if type(name) is not str:
            raise Unavailable()
        ident = name.rsplit('/', 1)[-1]
        if name != db.path((collection, ident)) or ident in docs:
            raise Unavailable()
        docs[ident] = doc
    return docs


def _current_owner(db, tx, publication, source):
    owner_key, digest = source.get('ownerKey'), source.get('sha256')
    if not all(is_match(item, DIGEST) for item in (publication, owner_key, digest)):
        raise Unavailable()
    jobs = _exact_docs(db, tx, 'expertV2TrustedJobs', 'publicationId', publication,
                       mask=('status', 'owner', 'publicationId', 'reviewSha256'))
    if len(jobs) != 1:
        raise Unavailable()
    job, doc = next(iter(jobs.items()))
    prefix, _, local = job.partition('-')
    trusted = decode_fields(doc.get('fields', {}))
    if (prefix != owner_key or not is_match(local, JOB_ID)
            or sha256(job.encode('ascii')).hexdigest() != publication
            or any(trusted.get(k) != v for k, v in (('status', 'published'), ('owner', owner_key),
                ('publicationId', publication), ('reviewSha256', digest)))):
        raise Unavailable()
    review, = db.read(tx, ('expertV2PrivateReviews', job), mask=['ownerUid', 'sha256', 'mime'], require_complete=True)
    if review is None:
        raise Unavailable()
    uid = review.fields.get('ownerUid')
    if (not is_match(uid, UID) or sha256(uid.encode('ascii')).hexdigest() != owner_key
            or review.fields.get('sha256') != digest or review.fields.get('mime') != 'image/png'):
        raise Unavailable()
    collection, key = native_erasure_operation_path(uid)
    paths = (('communityAccountErasureAccountGenerations', uid), (collection, key), (collection, key.upper()),
             ('communityAccountErasureOwnerFences', key), ('communityAccountErasureOwnerFences', key.upper()),
             ('communityVectorAccountVisibility', uid), ('communityVectorOwnerVisibility', uid),
             ('communityAccountVisibility', owner_key))
    rows = db.read(tx, *paths, require_complete=True)
    generation = rows[0].fields.get('createdAtMs') if rows[0] is not None else None
    if (type(generation) is not int or generation <= 0 or any(row is not None for row in rows[1:5])
            or any(row is not None and row.fields.get('state') != 'visible' for row in rows[5:])):
        raise Unavailable()
    return uid, generation, dict(zip(('vector', 'owner', 'expert'), (row is not None for row in rows[5:]), strict=True))


def _epoch_ms(value):
    seconds, fraction = timestamp(value)
    whole = datetime.strptime(seconds, '%Y-%m-%dT%H:%M:%S').replace(tzinfo=timezone.utc)
    return int(whole.timestamp()) * 1000 + int(fraction[:3])


def _source_asset(db, tx, publication, exact_doc, cutoff, allow_timestamp_repair, expected):
    path = (SOURCE, publication)
    row, = db.read(tx, path, require_complete=True)
    if row is None or row.version != exact_doc.get('updateTime'):
        raise Unavailable()
    data = row.fields
    if (data.get('status') != 'published' or data.get('publicationVisibility', 'visible') != 'visible'
            or data.get('mime') != 'image/png' or publication != expected['publicationId']
            or data.get('sha256') != expected['sha256'] or data.get('ownerKey') != expected['ownerKey']):
        raise Unavailable()
    uid, generation, visibility = _current_owner(db, tx, publication, data)
    if generation != expected['generation']:
        raise Unavailable()
    created = exact_doc.get('createTime')
    if (type(created) is not str or type(row.version) is not str
            or timestamp(created) > timestamp(row.version) or _epoch_ms(created) < generation):
        raise Unavailable()
    at = data.get('publishedAt')
    repair = None
    if 'publishedAt' not in data:
        if allow_timestamp_repair is not True:
            raise Unavailable()
        at = Timestamp(created)
        repair = db.write(path, {'publishedAt': at}, version=row.version)
        repair['updateMask'] = {'fieldPaths': ['publishedAt']}
    if (type(at) is not Timestamp or timestamp(at.value) > timestamp(cutoff)
            or _epoch_ms(at.value) < generation):
        raise Unavailable()
    x, y = data.get('hotspotX'), data.get('hotspotY')
    if not all(type(v) in (int, float) and 0 <= v <= .99 for v in (x, y)):
        raise Unavailable()
    image = _expert_png(data)
    if sha256(image).hexdigest() != data['sha256']:
        raise Unavailable()
    opaque = token('expert', publication, at.value)
    public = {'schema': 1, 'publicationId': publication, 'mime': 'image/png', 'sha256': data['sha256'],
              'hotspotX': x, 'hotspotY': y, 'payload': image}
    private = {'schema': 1, 'ownerUid': uid, 'generation': generation, 'sourceId': publication,
               'publishedAt': at, 'visibility': visibility, 'guestAssetReadEnabled': True}
    return opaque, at, public, private, repair


def _pages(ids):
    if len(ids) != len(set(ids)) or len(ids) > MAX_SOURCES:
        raise Unavailable()
    revision = sha256(('pointify-expert-pages-v1\n' + '\n'.join(ids)).encode('ascii')).hexdigest()
    keys = ['latest'] + [sha256((revision + '\n' + str(i)).encode('ascii')).hexdigest()
                         for i in range(1, max(1, (len(ids) + 24) // 25))]
    pages = {key: {'schema': 1, 'ids': ids[25*i:25*(i+1)],
                   'next': keys[i+1] if i+1 < len(keys) else None} for i, key in enumerate(keys)}
    return revision, pages


def reconcile_reviewed_expert_images(db, *, reviewed_publications, cutoff, apply=False, allow_timestamp_repair=False):
    """Only exact reviewed existing PNGs; no source creation or unrelated writes.

    The protected caller supplies exact reviewed publication, GitHub PNG digest,
    trusted owner key and account generation; none are returned or logged.
    Entire source, job/review, owner fences, current page receipts and CAS writes
    share one transaction. An unknown/missing observation never opens the writer.
    """
    if (db.prefix != PREFIX or type(apply) is not bool or type(allow_timestamp_repair) is not bool
            or type(reviewed_publications) is not list or not 1 <= len(reviewed_publications) <= MAX_SOURCES):
        raise Unavailable()
    expected = {}
    digest_owners = {}
    for row in reviewed_publications:
        if (type(row) is not dict or set(row) != {'publicationId', 'sha256', 'ownerKey', 'generation'}
                or not all(is_match(row[key], DIGEST) for key in ('publicationId', 'sha256', 'ownerKey'))
                or type(row['generation']) is not int or row['generation'] <= 0
                or row['publicationId'] in expected or row['sha256'] in digest_owners):
            raise Unavailable()
        expected[row['publicationId']] = dict(row)
        digest_owners[row['sha256']] = row['publicationId']
    timestamp(cutoff)

    def update(tx):
        if not tx:
            raise Unavailable()
        core, gallery, queue = db.read(tx, ('config', 'community'), CONFIG, ('config', 'expertRecipeQueue'),
                                      require_complete=True)
        if (any(row is None for row in (core, gallery, queue)) or core.fields.get('enabled') is not True
                or core.fields.get('publicReadEnabled') is not True or gallery.fields.get('enabled') is not True
                or queue.fields.get('enabled') is not True or (apply and
                    gallery.fields.get('expertImageInventoryWriterEnabled') is not True)):
            raise Unavailable()
        old_revision = gallery.fields.get('expertImagePageRevision')
        if not is_match(old_revision, DIGEST):
            raise Unavailable()
        docs = _exact_docs(db, tx, SOURCE, 'status', 'published', limit=MAX_SOURCES+1, mask=('sha256',))
        if len(docs) > MAX_SOURCES:
            raise Unavailable()
        selected = {}
        for publication, doc in docs.items():
            data = decode_fields(doc.get('fields', {}))
            digest = data.get('sha256')
            if publication not in expected:
                # A replacement or duplicate using the reviewed bytes is not
                # authority to publish a different source or creator.
                if type(digest) is str and digest in digest_owners:
                    raise Unavailable()
                continue
            if digest != expected[publication]['sha256']:
                raise Unavailable()
            selected[publication] = _source_asset(db, tx, publication, doc, cutoff,
                                                  allow_timestamp_repair, expected[publication])
        if set(selected) != set(expected):
            raise Unavailable()
        ordered = sorted(selected.values(), key=lambda item: (timestamp(item[1].value), item[0]), reverse=True)
        ids = [item[0] for item in ordered]
        revision, pages = _pages(ids)
        desired = {}
        repairs = []
        for opaque, _, asset, binding, repair in ordered:
            desired[('communityGalleryExpertAssets', opaque)] = asset
            desired[('communityGalleryExpertAssetBindings', opaque)] = binding
            if repair is not None:
                repairs.append(repair)
        if sum(len(item[2]['payload']) for item in ordered) > 6_000_000:
            raise Unavailable()
        # Verify the complete currently active page chain; never drop an existing
        # visible entry just because the reviewed digest set was incomplete.
        current_keys, current_ids, page_key = set(), set(), 'latest'
        while page_key is not None:
            if page_key in current_keys or len(current_keys) >= 10:
                raise Unavailable()
            current_keys.add(page_key)
            page, receipt = db.read(tx, ('communityGalleryImagePages', page_key),
                                    ('communityGalleryImagePageReceipts', page_key), require_complete=True)
            if (page is None or receipt is None or receipt.fields != {'revision': old_revision, 'page': page.fields}
                    or set(page.fields) != {'schema', 'ids', 'next'} or type(page.fields.get('schema')) is not int
                    or page.fields['schema'] != 1):
                raise Unavailable()
            members, successor = page.fields['ids'], page.fields['next']
            if (type(members) is not list or len(members) > 25 or len(set(members)) != len(members)
                    or not all(is_match(v, DIGEST) for v in members) or current_ids.intersection(members)
                    or (successor is not None and (not is_match(successor, DIGEST) or len(members) != 25))):
                raise Unavailable()
            current_ids.update(members)
            page_key = successor
        if not current_ids.issubset(ids):
            raise Unavailable()
        for key, page in pages.items():
            desired[('communityGalleryImagePages', key)] = page
            desired[('communityGalleryImagePageReceipts', key)] = {'revision': revision, 'page': page}
        writes = list(repairs)
        # Refuse orphaned/partial assets rather than silently adopting them.
        pair_rows = {}
        for opaque in ids:
            pair = (('communityGalleryExpertAssets', opaque), ('communityGalleryExpertAssetBindings', opaque))
            records = db.read(tx, *pair, require_complete=True)
            if (records[0] is None) != (records[1] is None):
                raise Unavailable()
            pair_rows.update(zip(pair, records, strict=True))
        for path, values in desired.items():
            if path in pair_rows:
                old = pair_rows[path]
            else:
                old, = db.read(tx, path, require_complete=True)
            if old is None:
                writes.append(db.write(path, values, exists=False))
            elif old.fields != values:
                if path[0] not in ('communityGalleryImagePages', 'communityGalleryImagePageReceipts') or path[1] not in current_keys:
                    raise Unavailable()
                writes.append(db.write(path, values, version=old.version))
        if old_revision != revision:
            write = db.write(CONFIG, {'expertImagePageRevision': revision}, version=gallery.version)
            write['updateMask'] = {'fieldPaths': ['expertImagePageRevision']}
            writes.append(write)
        if len(writes) > MAX_WRITES:
            raise Unavailable()
        return ({'images': len(ids), 'pages': len(pages), 'timestampRepairs': len(repairs),
                 'wouldWrite': len(writes), 'applied': apply}, writes if apply else [])

    return db.transact(update, read_only=not apply)
