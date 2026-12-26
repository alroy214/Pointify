"""Unmounted, default-off Expert-only protected dry-run; no write or apply route."""
from hashlib import sha256
from hmac import compare_digest, digest
import json
import re
from time import monotonic

from firebase_gallery_attribution import DIGEST, UID, is_match
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_expert_image_reconcile import PREFIX, SOURCE, CONFIG, MAX_SOURCES, reconcile_reviewed_expert_images
from firestore_server import fields, native_erasure_operation_path
from regular_gallery_github_read import _verify, _reply, REPOSITORY, REPOSITORY_ID, REF

AUDIENCE = 'urn:pointify:render:preview:expert-projection-review:v1'
ROUTE = '/api/expert/v2/gallery/expert-projection-review'
WORKFLOW = REPOSITORY + '/.github/workflows/expert-gallery-projection-review.yml@' + REF
ENVIRONMENT = 'pointify-preview-expert-projection-review'
OWNER_ID = '31711733'
SOURCE_SHA = re.compile(r'[a-f0-9]{40}')
RUN_ID = re.compile(r'[1-9][0-9]{0,19}')
MAX_REVIEWED = 25
SECONDS = 60


def _json(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=True, allow_nan=False).encode('ascii')


def _hmac(key, domain, value):
    return digest(key, domain.encode('ascii') + b'\n' + _json(value), 'sha256').hex()


def _manifest(rows):
    if type(rows) not in (list, tuple) or not 1 <= len(rows) <= MAX_REVIEWED:
        raise Unavailable()
    result = {}
    digests = set()
    for row in rows:
        if (type(row) is not dict or set(row) != {'publicationId', 'sha256', 'ownerKey', 'generation'}
                or not all(is_match(row[k], DIGEST) for k in ('publicationId', 'sha256', 'ownerKey'))
                or type(row['generation']) is not int or row['generation'] <= 0
                or row['publicationId'] in result or row['sha256'] in digests):
            raise Unavailable()
        result[row['publicationId']] = dict(row)
        digests.add(row['sha256'])
    return tuple(result[k] for k in sorted(result))


def manifest_commitment(key, rows):
    if type(key) is not bytes or len(key) != 32:
        raise Unavailable()
    return _hmac(key, 'pointify-expert-projection-manifest-v1', _manifest(rows))


class _DryRunDB:
    """Expose only exact read/query operations. Planned writes exist only in memory."""
    prefix = PREFIX

    def __init__(self, db, manifest, key, cutoff, source, run_id, *, clock=monotonic):
        if getattr(db, 'prefix', None) != PREFIX:
            raise Unavailable()
        self._db = db
        self._manifest = {row['publicationId']: row for row in manifest}
        self._key = key
        self._cutoff = cutoff
        self._source = source
        self._run_id = run_id
        self._clock = clock
        self._deadline = clock() + SECONDS
        self._active = None
        self._owners = set()
        self._evidence = {}
        self._plans = []
        self._commitment = None

    def _check(self, tx):
        if not tx or self._active != tx or self._clock() >= self._deadline:
            raise Unavailable()

    def path(self, path):
        if (type(path) is not tuple or len(path) != 2 or not all(type(part) is str for part in path)
                or any('/' in part for part in path)):
            raise Unavailable()
        return PREFIX + '/' + '/'.join(path)

    def _observe(self, name, value):
        if name in self._evidence and self._evidence[name] != value:
            raise Unavailable()
        self._evidence[name] = value

    def _job(self, job):
        if type(job) is not str or not job.isascii():
            return False
        publication = sha256(job.encode('ascii')).hexdigest()
        return publication in self._manifest and job.startswith(self._manifest[publication]['ownerKey'] + '-')

    def _allowed_read(self, path):
        collection, key = path
        if path in (('config', 'community'), CONFIG, ('config', 'expertRecipeQueue')):
            return True
        if collection == SOURCE:
            return key in self._manifest
        if collection == 'expertV2PrivateReviews':
            return self._job(key)
        if collection in ('communityGalleryImagePages', 'communityGalleryImagePageReceipts'):
            return key == 'latest' or is_match(key, DIGEST)
        if collection in ('communityGalleryExpertAssets', 'communityGalleryExpertAssetBindings'):
            return is_match(key, DIGEST)
        for uid in self._owners:
            op, erase = native_erasure_operation_path(uid)
            owner_key = sha256(uid.encode('ascii')).hexdigest()
            if (path in ((op, erase), (op, erase.upper()), ('communityAccountErasureOwnerFences', erase),
                         ('communityAccountErasureOwnerFences', erase.upper()), ('communityAccountErasureAccountGenerations', uid),
                         ('communityVectorAccountVisibility', uid), ('communityVectorOwnerVisibility', uid),
                         ('communityAccountVisibility', owner_key))):
                return True
        return False

    def read(self, tx, *paths, mask=None, require_complete=False):
        self._check(tx)
        if require_complete is not True or not paths or not all(self._allowed_read(path) for path in paths):
            raise Unavailable()
        rows = self._db.read(tx, *paths, mask=mask, require_complete=True)
        self._check(tx)
        if len(rows) != len(paths):
            raise Unavailable()
        for path, row in zip(paths, rows, strict=True):
            if row is not None:
                timestamp(row.version)
                if path[0] == 'expertV2PrivateReviews':
                    uid = row.fields.get('ownerUid')
                    if not is_match(uid, UID) or not path[1].startswith(sha256(uid.encode('ascii')).hexdigest() + '-'):
                        raise Unavailable()
                    self._owners.add(uid)
            self._observe(self.path(path), row.version if row is not None else None)
        return rows

    def request(self, method, suffix, body):
        if method != 'POST' or suffix != ':runQuery' or type(body) is not dict or set(body) != {'transaction', 'structuredQuery'}:
            raise Unavailable()
        tx = body['transaction']
        self._check(tx)
        query = body['structuredQuery']
        expected_keys = {'from', 'select', 'where', 'limit'}
        if type(query) is not dict or set(query) != expected_keys:
            raise Unavailable()
        allowed_queries = [
            {'from': [{'collectionId': SOURCE}], 'select': {'fields': [{'fieldPath': 'sha256'}]},
             'where': {'fieldFilter': {'field': {'fieldPath': 'status'}, 'op': 'EQUAL', 'value': {'stringValue': 'published'}}},
             'limit': MAX_SOURCES+1}]
        for publication in self._manifest:
            allowed_queries.append({'from': [{'collectionId': 'expertV2TrustedJobs'}],
                'select': {'fields': [{'fieldPath': k} for k in ('status', 'owner', 'publicationId', 'reviewSha256')]},
                'where': {'fieldFilter': {'field': {'fieldPath': 'publicationId'}, 'op': 'EQUAL',
                    'value': {'stringValue': publication}}}, 'limit': 2})
        if query not in allowed_queries:
            raise Unavailable()
        rows = self._db.request(method, suffix, body)
        self._check(tx)
        if type(rows) is not list or not rows or len(rows) > query['limit'] + 1:
            raise Unavailable()
        observed = []
        for row in rows:
            if type(row) is not dict or not row.get('readTime'):
                raise Unavailable()
            if 'document' not in row:
                continue
            doc = row['document']
            name, version = doc.get('name'), doc.get('updateTime')
            if type(name) is not str or not name.startswith(PREFIX + '/') or type(version) is not str:
                raise Unavailable()
            timestamp(version)
            self._observe(name, version)
            observed.append([name, version, doc.get('createTime'), doc.get('fields')])
        # Exact scan/filter/result identity, including missing or extra current data.
        self._observe('query:' + _json(query).decode('ascii'), sorted(observed, key=lambda item: item[0]))
        return rows

    def write(self, path, values, *, version=None, exists=None):
        # Do not delegate, even to the original Firestore write constructor.
        if not self._active or not self._allowed_read(path):
            raise Unavailable()
        if path[0] not in (SOURCE, 'config', 'communityGalleryExpertAssets',
                           'communityGalleryExpertAssetBindings', 'communityGalleryImagePages', 'communityGalleryImagePageReceipts'):
            raise Unavailable()
        name = self.path(path)
        if name not in self._evidence:
            raise Unavailable()
        previous = self._evidence[name]
        if (previous is None and (exists is not False or version is not None)) or (
                previous is not None and (version != previous or exists is not None)):
            raise Unavailable()
        planned = {'update': {'name': name, 'fields': fields(values)}, 'currentDocument':
                   {'exists': False} if previous is None else {'updateTime': previous}}
        self._plans.append(planned)
        return planned

    def transact(self, callback, *, read_only=False):
        if read_only is not True or self._active is not None or self._commitment is not None:
            raise Unavailable()
        def transaction(tx):
            self._owners = set()
            self._evidence = {}
            self._plans = []
            self._active = tx
            try:
                self._check(tx)
                outcome, writes = callback(tx)
                self._check(tx)
                if writes != [] or type(outcome) is not dict or outcome.get('applied') is not False or outcome.get('wouldWrite') != len(self._plans):
                    raise Unavailable()
                payload = [AUDIENCE, ENVIRONMENT, self._run_id, self._source, self._cutoff,
                           list(self._manifest.values()), self._evidence, self._plans, outcome]
                self._commitment = _hmac(self._key, 'pointify-expert-projection-plan-v2', payload)
                return outcome, []  # No underlying write can occur.
            finally:
                self._active = None
        result = self._db.transact(transaction, read_only=True)
        if not is_match(self._commitment, DIGEST):
            raise Unavailable()
        return result


def _request(env):
    length = env.get('CONTENT_LENGTH')
    if (env.get('CONTENT_TYPE') != 'application/json' or env.get('HTTP_TRANSFER_ENCODING')
            or env.get('HTTP_CONTENT_ENCODING') or type(length) is not str or not re.fullmatch(r'[1-9][0-9]{0,2}', length)
            or int(length) > 64):
        raise Unavailable()
    raw = env['wsgi.input'].read(int(length))
    if type(raw) is not bytes or len(raw) != int(length) or raw != b'{"schema":1,"mode":"dry-run"}':
        raise Unavailable()


def make_expert_projection_review(db_factory, jwks, *, enabled=False, approved_source=None, approved_run_id=None,
                                  cutoff=None, private_manifest=None, expected_manifest_commitment=None, commitment_key=None):
    """Factory only. New distinct audience, exact pinned source/run, no caller selectors.

    All private inputs come from separately reviewed future server configuration.
    Nothing is mounted or provisioned by this module. Never accept apply.
    Same valid bearer may repeat bounded read-only proof; no nonce or apply authority.
    Any future apply requires separate review and durable one-time consumption.
    """
    manifest = None
    if (enabled is True and is_match(approved_source, SOURCE_SHA) and is_match(approved_run_id, RUN_ID)
            and type(commitment_key) is bytes and len(commitment_key) == 32
            and is_match(expected_manifest_commitment, DIGEST)):
        try:
            timestamp(cutoff)
            candidate = _manifest(private_manifest)
            if compare_digest(manifest_commitment(commitment_key, candidate), expected_manifest_commitment):
                manifest = candidate
        except Exception:
            manifest = None
    claims = {'repository': REPOSITORY, 'repository_id': REPOSITORY_ID, 'actor_id': OWNER_ID,
              'ref': REF, 'ref_type': 'branch', 'workflow_ref': WORKFLOW, 'workflow_sha': approved_source,
              'sha': approved_source, 'run_id': approved_run_id, 'run_attempt': '1',
              'event_name': 'workflow_dispatch', 'environment': ENVIRONMENT, 'runner_environment': 'github-hosted',
              'sub': 'repo:' + REPOSITORY + ':environment:' + ENVIRONMENT}

    def app(env, start):
        if (manifest is None or env.get('PATH_INFO') != ROUTE or env.get('REQUEST_METHOD') != 'POST'
                or env.get('QUERY_STRING', '')):
            return _reply(start, '404 Not Found', {'status': 'not_found'})
        if not _verify(env.get('HTTP_AUTHORIZATION'), jwks, audience=AUDIENCE, required=claims, allow_github_x5t=True):
            return _reply(start, '403 Forbidden', {'status': 'forbidden'})
        try:
            _request(env)
        except Exception:
            return _reply(start, '400 Bad Request', {'status': 'invalid_request'})
        try:
            dry = _DryRunDB(db_factory(), manifest, commitment_key, cutoff, approved_source, approved_run_id)
            summary = reconcile_reviewed_expert_images(dry, reviewed_publications=list(manifest), cutoff=cutoff,
                                                       apply=False, allow_timestamp_repair=True)
            return _reply(start, '200 OK', {'schema': 1, 'status': 'reviewed', 'images': summary['images'],
                'pages': summary['pages'], 'timestampRepairs': summary['timestampRepairs'],
                'wouldWrite': summary['wouldWrite'], 'planCommitment': dry._commitment})
        except Exception:
            return _reply(start, '503 Service Unavailable', {'status': 'unavailable'})
    return app
