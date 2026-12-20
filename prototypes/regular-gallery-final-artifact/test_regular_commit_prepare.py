"""Synthetic prepare→finalized reader compatibility. Never opens Firestore."""
from dataclasses import replace
from io import BytesIO
import unittest

from PIL import Image

from firebase_gallery_vector import Unavailable
from regular_commit_prepare import ReadEvidence, TrustedRegularWork, prepare_first_create, render_candidate
from regular_final_contract import RegularFinalSnapshot, Versioned, select_saved_regular_png

FIRST = "2026-12-20T00:00:00.121Z"
LATER = "2026-12-20T00:00:00.123Z"
FINAL = "2026-12-20T00:00:00.124Z"


def before():
    work = TrustedRegularWork("1" * 64, "2" * 64, "3" * 64, 20)
    vector = {"status": "published", "hasImage": False, "version": 1,
              "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                          "size": 24, "stroke": 1, "opacity": .9, "x": .25, "y": .3}}
    return ReadEvidence(work, Versioned(vector, FIRST), True, True)


def fixture_render(_record, *, trusted_revision):
    assert len(trusted_revision) == 64
    image = Image.new("RGBA", (100, 100))
    image.paste("white", (15, 12, 20, 26))
    stream = BytesIO()
    image.save(stream, format="PNG")
    return stream.getvalue()


def make_candidate(snapshot, renderer=fixture_render):
    return render_candidate(snapshot, render_png=renderer, enabled=True)


def after_atomic_commit(current, proposals):
    # Test-only assignment of a common storage-provided version to committed writes.
    return replace(current, final=Versioned(proposals.final, FINAL),
                   pointer=Versioned(proposals.pointer, FINAL),
                   sidecar=Versioned(proposals.sidecar, FINAL))


class RegularCommitPrepareTests(unittest.TestCase):
    def test_no_final_pointer_until_commit_and_post_commit_reader_exact_bytes(self):
        initial = before()
        drawn = make_candidate(initial)
        pending = prepare_first_create(drawn, initial, enabled=True)
        self.assertIsNone(initial.final)
        self.assertIsNone(initial.pointer)
        self.assertIsNone(initial.sidecar)
        self.assertIs(pending.exists, False)
        committed = after_atomic_commit(initial, pending)
        work = committed.work
        selected = select_saved_regular_png(RegularFinalSnapshot(
            committed.source, work.publication_key, work.incarnation, work.auth_generation,
            committed.owner_visible, committed.erasure_clear, committed.final, committed.pointer, committed.sidecar,
        ), expected_operation=work.operation, enabled=True)
        self.assertEqual(selected, drawn.png)
        self.assertIsNone(prepare_first_create(drawn, committed, enabled=True))

    def test_concurrent_hide_or_owner_hide_before_finalize_produces_no_pointer(self):
        initial = before()
        drawn = make_candidate(initial)
        hidden = Versioned(initial.source.fields | {"status": "hidden"}, LATER)
        for racing_write in (replace(initial, source=hidden), replace(initial, owner_visible=False)):
            with self.assertRaises(Unavailable):
                prepare_first_create(drawn, racing_write, enabled=True)
            self.assertIsNone(racing_write.pointer)

    def test_new_publication_of_same_pixels_cannot_finalize_stale_incarnation(self):
        initial = before()
        stale = make_candidate(initial)
        later = replace(initial, work=replace(initial.work, incarnation="9" * 64, operation="8" * 64),
                        source=replace(initial.source, version=LATER))
        candidate = make_candidate(later)
        self.assertEqual(stale.png, candidate.png)
        with self.assertRaises(Unavailable):
            prepare_first_create(stale, later, enabled=True)
        self.assertIsNone(later.pointer)
        self.assertEqual(prepare_first_create(candidate, later, enabled=True).pointer["incarnation"], "9" * 64)

    def test_conflicting_partial_or_independent_commit_fail_closed(self):
        initial = before()
        drawn = make_candidate(initial)
        proposal = prepare_first_create(drawn, initial, enabled=True)
        full = after_atomic_commit(initial, proposal)
        for corrupted in (
            replace(full, final=None),
            replace(full, pointer=replace(full.pointer, version=LATER)),
            replace(full, pointer=replace(full.pointer, fields=proposal.pointer | {"operationId": "5" * 64})),
        ):
            with self.assertRaises(Unavailable):
                prepare_first_create(drawn, corrupted, enabled=True)

    def test_off_and_stale_eligibility_never_render_or_prepare(self):
        initial = before()
        with self.assertRaises(Unavailable):
            render_candidate(initial, render_png=lambda *a, **k: self.fail("unexpected render"))
        with self.assertRaises(Unavailable):
            make_candidate(replace(initial, erasure_clear=False), lambda *a, **k: self.fail("unexpected render"))
        with self.assertRaises(Unavailable):
            prepare_first_create(make_candidate(initial), initial)


if __name__ == "__main__":
    unittest.main()
