"""Run exact #419 fixture with #414's admitted candidate attached to #424.

Usage in the demo job only: python -m test_regular_candidate_wire_demo assemble DIR
or (invoked by the derived Node fixture) one of the two emulator cases.
"""
from pathlib import Path
import shutil
import sys

from firebase_gallery_vector import Unavailable
from regular_candidate_wire_demo import (
    UID, _observe, finalize_verified_fixture_candidate, read_verified_fixture_png,
)
from regular_firestore_wire_demo import PROJECT, _Loopback
from test_regular_firestore_wire_demo import png_fixture


def assemble(source):
    original = (source / "fixture.mjs").read_text()
    def exact(old, new):
        nonlocal original
        if original.count(old) != 1:
            raise ValueError("Pinned fixture shape changed")
        original = original.replace(old, new, 1)
    exact('const projectId = "demo-pointify-regular-rules";',
          f'const projectId = "{PROJECT}";')
    exact('import assert from "node:assert/strict";',
          'import assert from "node:assert/strict";\nimport { execFileSync } from "node:child_process";')
    exact('      ownerUid: uid, slot: "1", status: "draft", version: 1, hasImage: false,',
          '''      ownerUid: uid, slot: "1", status: "draft", version: 1, hasImage: false,
      pointer: { shape: "Arrow", fill: -1, outline: -16777216, size: 24,
        stroke: 1, opacity: 0.9, x: 0.25, y: 0.3 },''')
    marker = 'try {\n  await seed();\n  await assertSucceeds(publish(owner));'
    exact(marker, marker + '''
  execFileSync("python", ["-m", "test_regular_candidate_wire_demo", "success"], { stdio: "inherit" });
  await seed();
  await assertSucceeds(publish(owner));
  execFileSync("python", ["-m", "test_regular_candidate_wire_demo", "hidden"], { stdio: "inherit" });''')
    for name in ("fixture.rules", "first-publication.rules.inc"):
        shutil.copyfile(source / name, Path(name))
    Path("candidate-fixture.mjs").write_text(original)


def scenario(mode):
    db = _Loopback(True)
    initial, paths = db.transact(lambda tx: (_observe(db, tx), []), read_only=True)

    def group():
        return db.transact(
            lambda tx: (db.read(tx, paths.final, paths.pointer, paths.sidecar, require_complete=True), []),
            read_only=True,
        )

    assert group() == [None, None, None]
    if mode == "success":
        assert finalize_verified_fixture_candidate(render_png=png_fixture, debug_enabled=True)
        final, pointer, sidecar = group()
        assert final.version and final.version == pointer.version == sidecar.version
        assert read_verified_fixture_png(debug_enabled=True) == png_fixture(
            initial.source.fields, trusted_revision=initial.work.incarnation,
        )
        assert not finalize_verified_fixture_candidate(render_png=png_fixture, debug_enabled=True)
        assert group() == [final, pointer, sidecar]
        print("Exact Rules-authorized candidate -> atomic same-version final/head/PNG -> exact bytes")
        return
    if mode != "hidden":
        raise ValueError("Unknown fixture case")

    def hide_then_render(record, *, trusted_revision):
        db.request("POST", ":commit", {"writes": [
            db.write(("fixtureHidden", UID), {"hidden": True}, exists=False),
        ]})
        return png_fixture(record, trusted_revision=trusted_revision)

    try:
        finalize_verified_fixture_candidate(render_png=hide_then_render, debug_enabled=True)
    except Unavailable:
        assert group() == [None, None, None]
        print("Hidden after initial candidate read -> no final, pointer or payload created")
    else:
        raise AssertionError("Hidden candidate was finalized")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "assemble":
        assemble(Path(sys.argv[2]))
    elif len(sys.argv) == 2:
        scenario(sys.argv[1])
    else:
        raise SystemExit(2)
