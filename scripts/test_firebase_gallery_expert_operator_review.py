"""Offline real signed OIDC and no-write transaction fixtures for Expert review."""
from hashlib import sha256
from io import BytesIO
import json
from time import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import jwt
from cryptography.hazmat.primitives.asymmetric import rsa

from firebase_gallery_catalog import Unavailable
from firebase_gallery_expert_operator_review import (
    AUDIENCE, ENVIRONMENT, OWNER_ID, ROUTE, WORKFLOW, PREFIX, SOURCE, CONFIG, _DryRunDB,
    manifest_commitment, make_expert_projection_review,
)
from firestore_server import Document, fields
from regular_gallery_github_read import ISSUER, REPOSITORY, REPOSITORY_ID, REF

UID = 'synthetic-operator-owner'
OWNER = sha256(UID.encode()).hexdigest()
JOB = OWNER + '-fixture'
PUBLICATION = sha256(JOB.encode()).hexdigest()
PNG = b'synthetic exact image fixture'
PNG_SHA = sha256(PNG).hexdigest()
MANIFEST = [{'publicationId': PUBLICATION, 'sha256': PNG_SHA, 'ownerKey': OWNER, 'generation': 1}]
KEY = b'k' * 32
PIN = 'a' * 40
RUN = '1234'
CREATED = '2026-12-01T09:01:02Z'
VERSION = '2026-12-02T00:00:00Z'
CUTOFF = '2026-12-03T00:00:00Z'
BODY = b'{"schema":1,"mode":"dry-run"}'


class Fake:
    prefix = PREFIX

    def __init__(self):
        self.calls = []
        self.committed = []
        self.source = {'status': 'published', 'ownerKey': OWNER, 'mime': 'image/png', 'sha256': PNG_SHA,
                       'payload': PNG, 'hotspotX': .5, 'hotspotY': .5}
        self.job = {'status': 'published', 'owner': OWNER, 'publicationId': PUBLICATION, 'reviewSha256': PNG_SHA}
        revision = 'c' * 64
        page = {'schema': 1, 'ids': [], 'next': None}
        self.docs = {
            ('config', 'community'): Document(VERSION, {'enabled': True, 'publicReadEnabled': True}),
            CONFIG: Document(VERSION, {'enabled': True, 'expertImagePageRevision': revision}),
            ('config', 'expertRecipeQueue'): Document(VERSION, {'enabled': True}),
            (SOURCE, PUBLICATION): Document(VERSION, self.source),
            ('expertV2PrivateReviews', JOB): Document(VERSION, {'ownerUid': UID, 'sha256': PNG_SHA, 'mime': 'image/png'}),
            ('communityAccountErasureAccountGenerations', UID): Document(VERSION, {'createdAtMs': 1}),
            ('communityGalleryImagePages', 'latest'): Document(VERSION, page),
            ('communityGalleryImagePageReceipts', 'latest'): Document(VERSION, {'revision': revision, 'page': page}),
        }

    def read(self, tx, *paths, mask=None, require_complete=False):
        assert tx == 'transaction' and require_complete is True
        self.calls.append('read')
        return [self.docs.get(path) for path in paths]

    def request(self, method, suffix, body):
        assert (method, suffix, body['transaction']) == ('POST', ':runQuery', 'transaction')
        self.calls.append('query')
        collection = body['structuredQuery']['from'][0]['collectionId']
        if collection == SOURCE:
            ident, selected = PUBLICATION, {'sha256': PNG_SHA}
            version = self.docs[(SOURCE, PUBLICATION)].version
        else:
            assert collection == 'expertV2TrustedJobs'
            ident, selected, version = JOB, self.job, VERSION
        return [{'readTime': CUTOFF, 'document': {'name': PREFIX + '/' + collection + '/' + ident,
            'updateTime': version, 'createTime': CREATED, 'fields': fields(selected)}}]

    def write(self, *args, **kwargs):
        raise AssertionError('Review must not use underlying write')

    def transact(self, callback, *, read_only):
        assert read_only is True
        self.calls.append('readonly')
        result, writes = callback('transaction')
        self.committed.extend(writes)
        assert not writes
        return result


class ReviewTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.jwks = SimpleNamespace(get_signing_key=lambda kid: SimpleNamespace(key=cls.private.public_key()))

    def authorization(self, **changes):
        now = int(time())
        claims = {'iss': ISSUER, 'aud': AUDIENCE, 'iat': now-1, 'nbf': now-1, 'exp': now+60,
                  'repository': REPOSITORY, 'repository_id': REPOSITORY_ID, 'actor_id': OWNER_ID,
                  'ref': REF, 'ref_type': 'branch', 'workflow_ref': WORKFLOW, 'workflow_sha': PIN, 'sha': PIN,
                  'run_id': RUN, 'run_attempt': '1', 'event_name': 'workflow_dispatch',
                  'environment': ENVIRONMENT, 'runner_environment': 'github-hosted',
                  'sub': 'repo:' + REPOSITORY + ':environment:' + ENVIRONMENT}
        claims.update(changes)
        return 'Bearer ' + jwt.encode(claims, self.private, algorithm='RS256', headers={'kid': 'fixture'})

    def factory(self, db, **changes):
        params = {'enabled': True, 'approved_source': PIN, 'approved_run_id': RUN, 'cutoff': CUTOFF,
                  'private_manifest': MANIFEST, 'expected_manifest_commitment': manifest_commitment(KEY, MANIFEST),
                  'commitment_key': KEY}
        params.update(changes)
        return make_expert_projection_review(lambda: db, self.jwks, **params)

    def call(self, app, authorization=None, body=BODY, **changes):
        env = {'PATH_INFO': ROUTE, 'REQUEST_METHOD': 'POST', 'QUERY_STRING': '', 'CONTENT_TYPE': 'application/json',
               'CONTENT_LENGTH': str(len(body)), 'HTTP_AUTHORIZATION': authorization, 'wsgi.input': BytesIO(body)}
        env.update(changes)
        status = []
        with patch('firebase_gallery_expert_image_reconcile._expert_png', return_value=PNG):
            response = b''.join(app(env, lambda code, _: status.append(code)))
        return status[0], json.loads(response)

    def test_actual_signed_claim_and_manifest_commitment_with_zero_write(self):
        db = Fake()
        status, report = self.call(self.factory(db), self.authorization())
        self.assertEqual(status, '200 OK')
        self.assertEqual(set(report), {'schema', 'status', 'images', 'pages', 'timestampRepairs', 'wouldWrite', 'planCommitment'})
        self.assertEqual(report['images'], 1)
        self.assertEqual(report['timestampRepairs'], 1)
        self.assertGreater(report['wouldWrite'], 0)
        self.assertRegex(report['planCommitment'], r'^[a-f0-9]{64}$')
        self.assertEqual(db.committed, [])
        wire = json.dumps(report)
        for private in (UID, OWNER, PUBLICATION, PNG_SHA, VERSION):
            self.assertNotIn(private, wire)
        self.assertEqual(self.call(self.factory(Fake()), self.authorization())[1], report)

    def test_wrong_token_scope_never_reads(self):
        db = Fake()
        app = self.factory(db)
        for field, value in [('aud', 'regular-only'), ('actor_id', '0'), ('run_attempt', '2'), ('sha', 'b'*40),
                             ('workflow_sha', 'b'*40), ('workflow_ref', 'other'), ('run_id', '9999'),
                             ('environment', 'other'), ('sub', 'other'), ('ref', 'refs/heads/other'),
                             ('repository_id', '0'), ('event_name', 'push')]:
            self.assertEqual(self.call(app, self.authorization(**{field: value}))[0], '403 Forbidden')
        self.assertEqual(db.calls, [])

    def test_default_off_manifest_mismatch_and_invalid_request_do_not_read(self):
        db = Fake()
        token = self.authorization()
        for changes in ({'enabled': False}, {'approved_source': None}, {'approved_run_id': None},
                        {'expected_manifest_commitment': 'f' * 64}, {'commitment_key': None},
                        {'private_manifest': [{**MANIFEST[0], 'generation': 2}]}):
            self.assertEqual(self.call(self.factory(db, **changes), token)[0], '404 Not Found')
        app = self.factory(db)
        for body in (b'{"schema":1,"mode":"apply"}', b'{"schema":1,"mode":"dry-run","owner":"x"}', b'{}'):
            self.assertEqual(self.call(app, token, body)[0], '400 Bad Request')
        self.assertEqual(self.call(app, token, PATH_INFO='/other')[0], '404 Not Found')
        self.assertEqual(db.calls, [])

    def test_plan_commitment_changes_with_exact_current_document_version(self):
        db = Fake()
        first = self.call(self.factory(db), self.authorization())[1]['planCommitment']
        row = db.docs[('expertV2PrivateReviews', JOB)]
        db.docs[('expertV2PrivateReviews', JOB)] = Document('2026-12-02T01:00:00Z', row.fields)
        second = self.call(self.factory(db), self.authorization())[1]['planCommitment']
        self.assertNotEqual(first, second)
        self.assertEqual(db.committed, [])

    def test_plan_commitment_is_bound_to_review_run_environment_and_audience(self):
        db = Fake()
        token = self.authorization()
        first = self.call(self.factory(db), token)[1]['planCommitment']
        # One bearer may repeat the exact bounded read-only proof; never writes.
        self.assertEqual(self.call(self.factory(db), token)[1]['planCommitment'], first)
        other_run = '1235'
        self.assertEqual(self.call(self.factory(db, approved_run_id=other_run), token)[0], '403 Forbidden')
        second = self.call(self.factory(db, approved_run_id=other_run),
                           self.authorization(run_id=other_run))[1]['planCommitment']
        self.assertNotEqual(first, second)
        # Simulate a separately configured future domain, not an accepted caller substitution.
        other_environment = 'isolated-fixture-domain'
        with patch('firebase_gallery_expert_operator_review.ENVIRONMENT', other_environment):
            self.assertEqual(self.call(self.factory(db), token)[0], '403 Forbidden')
            alternate = self.authorization(environment=other_environment,
                sub='repo:' + REPOSITORY + ':environment:' + other_environment)
            third = self.call(self.factory(db), alternate)[1]['planCommitment']
        self.assertNotEqual(first, third)
        with patch('firebase_gallery_expert_operator_review.AUDIENCE', 'isolated-other-audience'):
            self.assertEqual(self.call(self.factory(db), token)[0], '403 Forbidden')
            fourth = self.call(self.factory(db), self.authorization(aud='isolated-other-audience'))[1]['planCommitment']
        self.assertNotEqual(first, fourth)
        self.assertEqual(db.committed, [])

    def test_wrong_project_and_stale_source_fail_closed(self):
        db = Fake()
        db.prefix = 'other-project'
        self.assertEqual(self.call(self.factory(db), self.authorization())[0], '503 Service Unavailable')
        self.assertEqual(db.calls, [])
        db = Fake()
        db.docs[(SOURCE, PUBLICATION)] = Document(VERSION, {**db.source, 'publicationVisibility': 'hidden'})
        self.assertEqual(self.call(self.factory(db), self.authorization())[0], '503 Service Unavailable')
        self.assertEqual(db.committed, [])

    def test_adapter_rejects_write_transaction_and_arbitrary_query(self):
        db = Fake()
        adapter = _DryRunDB(db, MANIFEST, KEY, CUTOFF, PIN, RUN)
        with self.assertRaises(Unavailable):
            adapter.transact(lambda _: ({}, []), read_only=False)
        def invalid(tx):
            adapter.request('POST', ':commit', {'transaction': tx})
        with self.assertRaises(Unavailable):
            adapter.transact(invalid, read_only=True)
        self.assertEqual(db.committed, [])


if __name__ == '__main__':
    unittest.main()
