"""Offline transaction contract for exact reviewed Expert page reconciliation."""
from hashlib import sha256
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'prototypes' / 'expert-community-publisher'))

from firebase_gallery_expert_image_reconcile import (
    PREFIX, SOURCE, CONFIG, _pages, _source_asset, reconcile_reviewed_expert_images,
)
from firebase_gallery_catalog import Unavailable
from firestore_server import Document, Timestamp

CREATED = '2026-12-01T09:01:02.123456Z'
VERSION = '2026-12-02T00:00:00Z'
CUTOFF = '2026-12-03T00:00:00Z'
PNG = b'fixture only'
DIGEST = sha256(PNG).hexdigest()
PUBLICATION = 'a' * 64
OWNER = ('synthetic-owner', 1, {'vector': False, 'owner': False, 'expert': False})
SOURCE_FIELDS = {'status': 'published', 'ownerKey': 'b' * 64, 'mime': 'image/png',
                 'sha256': DIGEST, 'payload': PNG, 'hotspotX': .5, 'hotspotY': .5}


class Fake:
    prefix = PREFIX

    def __init__(self):
        page = {'schema': 1, 'ids': [], 'next': None}
        revision = 'c' * 64
        self.docs = {
            ('config', 'community'): Document(VERSION, {'enabled': True, 'publicReadEnabled': True}),
            CONFIG: Document(VERSION, {'enabled': True, 'expertImagePageRevision': revision,
                                      'expertImageInventoryWriterEnabled': True}),
            ('config', 'expertRecipeQueue'): Document(VERSION, {'enabled': True}),
            (SOURCE, PUBLICATION): Document(VERSION, dict(SOURCE_FIELDS)),
            ('communityGalleryImagePages', 'latest'): Document(VERSION, page),
            ('communityGalleryImagePageReceipts', 'latest'): Document(VERSION, {'revision': revision, 'page': page}),
        }
        self.writes = []
        self.read_only = None

    def path(self, path):
        return self.prefix + '/' + '/'.join(path)

    def read(self, tx, *paths, require_complete=False, **kwargs):
        assert tx == 'fixture' and require_complete
        return [self.docs.get(path) for path in paths]

    def request(self, method, suffix, body):
        assert (method, suffix, body['transaction']) == ('POST', ':runQuery', 'fixture')
        return [{'readTime': VERSION, 'document': {
            'name': self.path((SOURCE, PUBLICATION)), 'createTime': CREATED, 'updateTime': VERSION,
            'fields': {'sha256': {'stringValue': DIGEST}}}}]

    def write(self, path, fields, *, version=None, exists=None):
        return {'path': path, 'fields': fields, 'version': version, 'exists': exists}

    def transact(self, callback, *, read_only):
        self.read_only = read_only
        outcome, self.writes = callback('fixture')
        return outcome


class ReconcileTests(unittest.TestCase):
    def test_exact_create_time_mask_and_current_receipt_are_atomic(self):
        db = Fake()
        with patch('firebase_gallery_expert_image_reconcile._current_owner', return_value=OWNER), \
                patch('firebase_gallery_expert_image_reconcile._expert_png', return_value=PNG):
            dry = reconcile_reviewed_expert_images(db, reviewed_digests=[DIGEST], cutoff=CUTOFF,
                                                   allow_timestamp_repair=True)
            self.assertEqual(dry['timestampRepairs'], 1)
            self.assertTrue(db.read_only)
            self.assertEqual(db.writes, [])
            applied = reconcile_reviewed_expert_images(db, reviewed_digests=[DIGEST], cutoff=CUTOFF,
                                                       apply=True, allow_timestamp_repair=True)
            self.assertEqual(applied['images'], 1)
        writes = {tuple(w['path']): w for w in db.writes}
        exact = writes[(SOURCE, PUBLICATION)]
        self.assertEqual(exact['fields'], {'publishedAt': Timestamp(CREATED)})
        self.assertEqual(exact['version'], VERSION)
        self.assertEqual(exact['updateMask'], {'fieldPaths': ['publishedAt']})
        page = writes[('communityGalleryImagePages', 'latest')]['fields']
        receipt = writes[('communityGalleryImagePageReceipts', 'latest')]['fields']
        self.assertEqual(receipt['page'], page)
        self.assertEqual(receipt['revision'], writes[CONFIG]['fields']['expertImagePageRevision'])
        self.assertEqual(writes[CONFIG]['updateMask'], {'fieldPaths': ['expertImagePageRevision']})

    def test_missing_creation_stale_source_or_hidden_fails_without_repair(self):
        with patch('firebase_gallery_expert_image_reconcile._current_owner', return_value=OWNER), \
                patch('firebase_gallery_expert_image_reconcile._expert_png', return_value=PNG):
            for data, metadata, allow in (
                (SOURCE_FIELDS, {'updateTime': VERSION}, True),
                (SOURCE_FIELDS, {'updateTime': CREATED, 'createTime': CREATED}, True),
                ({**SOURCE_FIELDS, 'publicationVisibility': 'hidden'}, {'updateTime': VERSION, 'createTime': CREATED}, True),
                (SOURCE_FIELDS, {'updateTime': VERSION, 'createTime': CREATED}, False),
            ):
                db = Fake()
                db.docs[(SOURCE, PUBLICATION)] = Document(VERSION, data)
                with self.assertRaises(Unavailable):
                    _source_asset(db, 'fixture', PUBLICATION, metadata, CUTOFF, allow)

    def test_page_bound_and_unique(self):
        ids = [sha256(str(i).encode()).hexdigest() for i in range(26)]
        revision, pages = _pages(ids)
        self.assertEqual(len(revision), 64)
        latest = pages['latest']
        self.assertEqual(latest['ids'], ids[:25])
        self.assertEqual(pages[latest['next']]['ids'], ids[25:])
        with self.assertRaises(Unavailable):
            _pages(ids + ids)

    def test_prior_receipt_mismatch_and_existing_row_not_dropped(self):
        for mismatch in (True, False):
            db = Fake()
            page = {'schema': 1, 'ids': ['d' * 64], 'next': None}
            db.docs[('communityGalleryImagePages', 'latest')] = Document(VERSION, page)
            if not mismatch:
                db.docs[('communityGalleryImagePageReceipts', 'latest')] = Document(
                    VERSION, {'revision': 'c' * 64, 'page': page})
            with patch('firebase_gallery_expert_image_reconcile._current_owner', return_value=OWNER), \
                    patch('firebase_gallery_expert_image_reconcile._expert_png', return_value=PNG):
                with self.assertRaises(Unavailable):
                    reconcile_reviewed_expert_images(db, reviewed_digests=[DIGEST], cutoff=CUTOFF,
                                                    apply=True, allow_timestamp_repair=True)
            self.assertEqual(db.writes, [])


if __name__ == '__main__':
    unittest.main()
