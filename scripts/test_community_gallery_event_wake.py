import unittest

from community_gallery_event_wake import SOURCE, WRITTEN, parse_authenticated_firestore_event


class GalleryEventWakeTest(unittest.TestCase):
    @staticmethod
    def event(subject="documents/designs/TestOwner_2", **changes):
        return dict(specversion="1.0", source=SOURCE, type=WRITTEN, id="provider-event-1",
                    subject=subject, data={"not_used": True}) | changes

    def test_duplicate_ignores_old_or_new_document_content(self):
        first = parse_authenticated_firestore_event(self.event(data={"status": "published"}))
        replay = parse_authenticated_firestore_event(self.event(data={"oldValue": {"status": "hidden"}}))
        self.assertEqual(first, replay)
        self.assertEqual(first.dispatch_arguments(), ("community-gallery-hourly.yml", {"ref": "main"}))
        self.assertNotIn("TestOwner", repr(first))

    def test_next_event_is_same_reconcile_request_not_replayed_change(self):
        new = parse_authenticated_firestore_event(self.event(id="new", data={"value": {"state": "hidden"}}))
        late = parse_authenticated_firestore_event(self.event(id="old", data={"value": {"state": "visible"}}))
        self.assertNotEqual(new, late)
        self.assertEqual(new.dispatch_arguments(), late.dispatch_arguments())

    def test_only_authoritative_preview_inputs_can_wake(self):
        for subject in ("documents/communityGalleryImagePages/latest",
                        "documents/communityGalleryCandidates/latest",
                        "documents/expertV2PrivateReviews/some_private_record",
                        "documents/designs/TestOwner_2/extra"):
            self.assertIsNone(parse_authenticated_firestore_event(self.event(subject)))
        self.assertIsNone(parse_authenticated_firestore_event(self.event(source=SOURCE.replace("preview", "prod"))))
        self.assertIsNone(parse_authenticated_firestore_event(self.event(id="bad\ntext")))
        for subject in ("documents/expertV2PublicMedia/" + "a" * 64,
                        "documents/communityAccountErasureOwnerFences/" + "A" * 64):
            self.assertIsNotNone(parse_authenticated_firestore_event(self.event(subject)))


if __name__ == "__main__":
    unittest.main()
