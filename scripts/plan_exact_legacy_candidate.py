"""Dormant one-target Recovery renderer. No transport, uploads or branch writes.

The two exact #32 records are historical legacy only. The protected coordinator
must first obtain a fresh #771 receipt and immutable complete GitHub baseline.
Existing asset adoption never uploads. Missing-both rendering happens only after
a separate authorized create-only operation has supplied immutable public IDs;
this module verifies the exact transition and independently re-reads both bytes.
No local/public free-text names or alias-derived author assumptions. The name
policy is the exact pure finite #745 implementation extracted here for review;
on integration both callers must use one shared implementation, not fork policy.
"""
from copy import deepcopy
from dataclasses import dataclass
from hashlib import sha256
import json
import re

from plan_exact_regular_adoption import (
    OLD_ALIAS, OLD_ID, OLD_STEM, OLD_PNG, OLD_PROFILE, OLD_IDS, OLD_RELEASE,
    LIBRARY, ORIGIN, _need, _source, _baseline, plan_adopt_only,
)
from review_missing_public_pairs import _inventory, ReconciliationUnavailable

MISSING_ID = "8e7ecec45eef528e9c11491d230b31db"
MISSING_STEM = "cursor-a14fd62abcaa7b7387e602c814203412074a05ddd1878ef9964c83bd48f75d42"
MISSING_PNG = "bac4a227a1091ceaa89271c9e1eee313e2814deff6f08679b4103e1b0c934d17"
MISSING_PROFILE = "354b8966a0b2d725acb420874941449dc4758ca18f85659850c948343465683a"
CREATOR = "pixel_otter_0260"
INDEX = LIBRARY + "/README.md"
CREATOR_PAGE = LIBRARY + "/creators/" + CREATOR + "/README.md"
LEDGER = LIBRARY + "/asset-index.json"


def _hex(value):
    return type(value) is str and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _pairs(items):
    value = dict(items)
    _need(len(value) == len(items))
    return value


# Versioned finite vocabulary. Display labels are not identity; distinct markers
# may share a label. Existing reviewed historical names remain separate overrides.
NAME_POLICY = "regular-color-shape-v1"
_SHAPE_LABELS = {
    "Arrow": "Arrow", "ClassicArrow": "Classic Arrow", "SlimArrow": "Slim Arrow",
    "LinkHand": "Link Hand", "TextBeam": "Text Beam", "Dot": "Dot", "Ring": "Ring",
    "Diamond": "Diamond", "Triangle": "Triangle", "Cross": "Cross", "ModernDex": "Modern DeX",
}
_PALETTE = (
    ("Black", 0x101010), ("Charcoal", 0x30353A), ("Slate", 0x65717B),
    ("Silver", 0xB0B6BE), ("White", 0xFFFFFF), ("Ivory", 0xFFF3D8),
    ("Red", 0xCC383C), ("Coral", 0xF0785B), ("Amber", 0xDFA84C), ("Gold", 0xF2CD50),
    ("Olive", 0x7E893A), ("Emerald", 0x249761), ("Mint", 0x86C8AB), ("Teal", 0x2D9FA3),
    ("Aqua", 0x5CCBDE), ("Blue", 0x447ACF), ("Navy", 0x223968), ("Violet", 0x8358C6),
    ("Lavender", 0xC0ACDF), ("Rose", 0xD46A9B), ("Brown", 0x80513A),
)
_NEUTRAL = frozenset({"Black", "Charcoal", "Slate", "Silver", "White"})
_PROFILE_KEYS = frozenset({"format", "version", "name", "shape", "fill", "outline", "size", "stroke",
                           "opacity", "x", "y", "image"})


def _color(argb):
    _need(type(argb) is int and -16777216 <= argb <= -1)
    rgb = argb & 0xFFFFFF

    def distance(entry):
        return sum((((rgb >> shift) & 255) - ((entry[1] >> shift) & 255)) ** 2 for shift in (16, 8, 0))

    # Ordered table is the explicit tie-break; no randomness or locale.
    return min(_PALETTE, key=distance)[0]


def generated_regular_title(profile, expected_digest):
    """Pure, receipt-bound naming from the canonical public vector profile only."""
    _need(type(profile) is bytes and 0 < len(profile) <= 8192 and _hex(expected_digest)
          and sha256(profile).hexdigest() == expected_digest)
    value = json.loads(profile.decode("utf-8"), object_pairs_hook=_pairs)
    _need(type(value) is dict and set(value) == _PROFILE_KEYS and value["format"] == "pointify-profile"
          and type(value["version"]) is int and value["version"] == 1 and value["image"] is None
          and value["name"] == "Community cursor" and type(value["shape"]) is str
          and value["shape"] in _SHAPE_LABELS)
    fill, outline = _color(value["fill"]), _color(value["outline"])
    color = outline if fill in _NEUTRAL and outline not in _NEUTRAL else fill
    title = color + " " + _SHAPE_LABELS[value["shape"]]
    _need(1 <= len(title) <= 40)
    return title



def _canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def _target(row):
    return {key: row[key] for key in ("type", "publicId", "stem", "pngSha256", "profileSha256")}


def _authorize_exact(row, asset_ids):
    actual = (row["publicId"], row["stem"], row["pngSha256"], row["profileSha256"])
    _need(row["creatorAlias"] == OLD_ALIAS and row["type"] == "legacy-regular")
    if actual == (OLD_ID, OLD_STEM, OLD_PNG, OLD_PROFILE):
        _need(asset_ids == OLD_IDS)
        return True
    _need(actual == (MISSING_ID, MISSING_STEM, MISSING_PNG, MISSING_PROFILE) and
          type(asset_ids) is tuple and len(asset_ids) == 2)
    return False


def _receipt(observation, expected):
    _need(type(observation) is dict and set(observation) == {"row", "png", "profile"})
    raw = observation["row"]
    _need(type(raw) is dict and set(raw) == set(expected) | {"creatorName", "creatorCommitment"})
    proof = dict(raw)
    name = proof.pop("creatorName")
    commitment = proof.pop("creatorCommitment")
    _need(name == "@" + CREATOR and _hex(commitment) and commitment == sha256(_canonical(
        [expected["creatorAlias"], expected["revision"], _target(expected), name])).hexdigest())
    clean = {"row": proof, "png": observation["png"], "profile": observation["profile"]}
    return _source(clean, expected)


def _card(stem, title, *, creator_page):
    prefix = "../../" if creator_page else ""
    href = prefix + "cursors/" + stem + ".md"
    image = ORIGIN + stem + ".png"
    owner = ("`" + CREATOR + "`" if creator_page else "[`"+CREATOR+"`](creators/"+CREATOR+"/)")
    return "\n".join((f"| **[{title}]({href})** |   |   |", "| :---: | :---: | :---: |",
        f'| <a href="{href}"><img src="{image}" alt="{title} cursor" width="47" height="47"></a> |   |   |',
        f"| {owner} |   |   |", f"| [Download]({ORIGIN}{stem}.pointify) |   |   |"))


def _append_regular(text, card):
    start, end = "\n## Regular\n", "\n## Expert\n"
    _need(type(text) is str and text.endswith("\n") and text.count(start) == 1 and text.count(end) == 1)
    head, tail = text.split(start)
    _need(end in tail)
    regular, expert = tail.split(end)
    # Preserve every unrelated byte; never re-render or reorder old rows.
    _need(regular.endswith("\n") and "No cursors listed in this category yet." not in regular)
    return head + start + regular + ("" if regular.endswith("\n\n") else "\n") + card + "\n\n" + end[1:] + expert


def _render_files(row, source, baseline, asset_ids):
    stem = row["stem"]
    title = generated_regular_title(source["profile"], row["profileSha256"])
    docs = baseline["documents"]
    _need(CREATOR_PAGE in docs and docs[CREATOR_PAGE].startswith("# " + CREATOR + "\n"))
    image, profile = ORIGIN + stem + ".png", ORIGIN + stem + ".pointify"
    detail = "\n\n".join((f"# {title}", "Type: Regular", "[`"+CREATOR+"`](../creators/"+CREATOR+"/)",
        f'<a href="{image}"><img src="{image}" alt="{title} cursor" width="260"></a>',
        f"[**Download image**]({image}) · [**Download cursor profile**]({profile})",
        "[Back to the cursor library](../README.md)")) + "\n"
    assets, ledger, _, details, _ = _inventory(baseline["inventory"])
    _need(all(name.rsplit(".",1)[0] in details for name in ledger))
    tracked = dict(ledger)
    for ident, suffix in zip(asset_ids, ("png", "pointify"), strict=True):
        name = stem + "." + suffix
        _need(name not in tracked and assets[name][0] == ident)
        tracked[name] = assets[name]
    rows = [dict(name=name, id=ident, size=size, sha256=digest)
            for name,(ident,digest,size) in sorted(tracked.items())]
    ledger_text = json.dumps({"schema":1,"release":baseline["inventory"]["releaseId"],"assets":rows},
                             sort_keys=True,separators=(",",":")) + "\n"
    return {INDEX:_append_regular(docs[INDEX], _card(stem,title,creator_page=False)),
        CREATOR_PAGE:_append_regular(docs[CREATOR_PAGE], _card(stem,title,creator_page=True)),
        f"{LIBRARY}/cursors/{stem}.md":detail, LEDGER:ledger_text}


@dataclass(frozen=True, repr=False)
class CandidateReview:
    main: str
    release: int
    source_revision: str
    stem: str
    branch: str
    files: tuple
    unlisted_before: frozenset
    unlisted_after: frozenset
    uploads: tuple = ()
    authorizes_writes: bool = False


def plan_exact_legacy_candidate(*, expected_main, expected, asset_ids, read_receipt,
                                read_baseline, read_public_asset, precreate_baseline=None, enabled=False):
    """Fresh read-only proof and deterministic *one-set* candidate documents.

    For missing-both, precreate_baseline is the independently captured immutable
    complete inventory before a separate create-only writer ran. Current inventory
    may differ only by the two exact newly verified asset IDs. No writer here.
    For ce98 existing exact pair, require no precreate evidence, no asset change,
    exact existing placeholder and only explicit single-target suppression lift.
    Future protected staging must re-prove current scope and exact comparison.
    """
    _need(enabled is True)
    expected = deepcopy(expected)
    lift = _authorize_exact(expected, asset_ids)
    _need((lift and precreate_baseline is None) or (not lift and type(precreate_baseline) is dict))
    first_raw = deepcopy(read_receipt())
    first = _receipt(first_raw, expected)
    baseline = deepcopy(read_baseline())
    def source():
        current = read_receipt()
        _need(current == first_raw)
        return _receipt(current, expected)
    def current_baseline():
        current = read_baseline()
        _need(current == baseline)
        return current
    if not lift:
        before = deepcopy(precreate_baseline)
        before_assets, before_ledger, browsed, details, _ = _inventory(before["inventory"])
        names = {expected["stem"]+".png", expected["stem"]+".pointify"}
        _need(not names & before_assets.keys() and not names & before_ledger.keys()
              and expected["stem"] not in browsed | details)
        normalized = deepcopy(baseline)
        normalized["inventory"]["assets"] = [row for row in normalized["inventory"]["assets"]
                                                    if row["name"] not in names]
        _need(normalized == before)
    review = plan_adopt_only(expected_main=expected_main, release_id=OLD_RELEASE,
         expected=expected, asset_ids=asset_ids, read_source=source, read_baseline=current_baseline,
         read_public_asset=read_public_asset, enabled=True, lift_exact_historical=lift)
    files = _render_files(expected, first, baseline, asset_ids)
    _need(source() == first and current_baseline() == baseline)
    after = baseline["unlisted"] - ({OLD_STEM} if lift else set())
    return CandidateReview(review.main, review.release_id, review.source_revision, review.stem,
                           "automation/community-recover-legacy-"+review.main+"-"+review.stem,
                           tuple(sorted(files.items())), baseline["unlisted"], frozenset(after))


def verify_exact_candidate(review, *, changed, deleted, before_unlisted, after_unlisted):
    """No implicit policy lift: exact candidate diff and exact policy delta only."""
    _need(type(review) is CandidateReview and review.authorizes_writes is False and review.uploads == ()
          and changed == dict(review.files) and deleted == () and before_unlisted == review.unlisted_before
          and after_unlisted == review.unlisted_after)
    return True


if __name__ == "__main__":
    import unittest
    class Tests(unittest.TestCase):
        def setUp(self):
            self.profile = _canonical({"format":"pointify-profile","version":1,"name":"Community cursor",
                "image":None,"shape":"Arrow","fill":-1,"outline":-16777216,"size":34,"stroke":2,
                "opacity":1,"x":.2,"y":.1})
            self.digest = sha256(self.profile).hexdigest()
            self.row = dict(type="legacy-regular", creatorAlias=OLD_ALIAS, publicId="a"*32,
                revision="b"*64, status="verified", stem="cursor-"+"c"*64,
                pngSha256="d"*64, profileSha256=self.digest, pngSize=7, profileSize=len(self.profile))
            self.index = "# Gallery\n\n## Regular\n\nold cards\n\n## Expert\n\nold expert\n"
            self.creator = self.index.replace("# Gallery", "# "+CREATOR)
            self.ids=(21,22)
            self.base={"inventory":{"complete":True,"main":"a"*40,"releaseId":OLD_RELEASE,
                "releaseTag":"community-cursor-library","assets":[
                dict(name=self.row["stem"]+s,id=i,sha256=d,size=z) for s,i,d,z in
                ((".png",21,"d"*64,7),(".pointify",22,self.digest,len(self.profile)))],
                "ledger":[],"browsed":[],"details":[],"detailPairs":[]},
                "documents":{INDEX:self.index,CREATOR_PAGE:self.creator}}
        def test_policy_verbatim_and_private_title_rejected(self):
            self.assertEqual(generated_regular_title(self.profile,self.digest),"White Arrow")
            bad=self.profile.replace(b"Community cursor",b"PRIVATE")
            with self.assertRaises(ReconciliationUnavailable): generated_regular_title(bad,sha256(bad).hexdigest())
            with self.assertRaises(ReconciliationUnavailable): generated_regular_title(self.profile,"0"*64)
        def test_render_preserves_unrelated_sections_and_links(self):
            files=_render_files(self.row,{"profile":self.profile},self.base,self.ids)
            self.assertEqual(len(files),4)
            self.assertIn("old cards",files[INDEX]); self.assertTrue(files[INDEX].endswith("## Expert\n\nold expert\n"))
            self.assertTrue(files[CREATOR_PAGE].endswith("## Expert\n\nold expert\n"))
            self.assertIn("White Arrow",files[INDEX]); self.assertIn(CREATOR,files[INDEX])
            self.assertEqual([r["id"] for r in json.loads(files[LEDGER])["assets"]],[21,22])
        def test_exact_guard(self):
            with self.assertRaises(ReconciliationUnavailable): _authorize_exact(self.row,self.ids)
            exact=self.row|dict(publicId=OLD_ID,stem=OLD_STEM,pngSha256=OLD_PNG,profileSha256=OLD_PROFILE)
            self.assertTrue(_authorize_exact(exact,OLD_IDS))
            with self.assertRaises(ReconciliationUnavailable): _authorize_exact(exact,self.ids)
        def test_candidate_no_unrelated_mutation(self):
            review=CandidateReview("a"*40,OLD_RELEASE,"b"*64,OLD_STEM,"review",(("doc","x"),),
                 frozenset({OLD_STEM,"other"}),frozenset({"other"}))
            self.assertTrue(verify_exact_candidate(review,changed={"doc":"x"},deleted=(),
                 before_unlisted=review.unlisted_before,after_unlisted=review.unlisted_after))
            with self.assertRaises(ReconciliationUnavailable): verify_exact_candidate(review,changed={"doc":"x","other":"y"},
                 deleted=(),before_unlisted=review.unlisted_before,after_unlisted=review.unlisted_after)
            with self.assertRaises(ReconciliationUnavailable): verify_exact_candidate(review,changed=dict(review.files),
                 deleted=(),before_unlisted=review.unlisted_before,after_unlisted=frozenset())
        def test_disabled_no_reads(self):
            def forbidden(): self.fail("unexpected read")
            with self.assertRaises(ReconciliationUnavailable): plan_exact_legacy_candidate(expected_main="a"*40,
                expected=self.row,asset_ids=self.ids,read_receipt=forbidden,read_baseline=forbidden,
                read_public_asset=forbidden)
        def test_receipt_creator_commitment_and_bytes(self):
            png=b"fixture"
            row=self.row|dict(pngSha256=sha256(png).hexdigest(),pngSize=len(png))
            name="@"+CREATOR
            commit=sha256(_canonical([row["creatorAlias"],row["revision"],_target(row),name])).hexdigest()
            obs=dict(row=row|dict(creatorName=name,creatorCommitment=commit),png=png,profile=self.profile)
            self.assertEqual(_receipt(obs,row)["row"],row)
            for change in (dict(creatorName="@wrong_0000"),dict(creatorCommitment="0"*64),dict(publicId="f"*32)):
                with self.assertRaises(ReconciliationUnavailable): _receipt(obs|dict(row=obs["row"]|change),row)
        def test_ledger_preserves_prior_assets_only(self):
            prior="cursor-"+"e"*64
            rows=[dict(name=prior+s,id=i,sha256="f"*64,size=5) for s,i in ((".png",31),(".pointify",32))]
            self.base["inventory"]["assets"]+=rows+[dict(name="cursor-"+"f"*64+".png",id=33,sha256="f"*64,size=5)]
            self.base["inventory"]["ledger"]=rows
            self.base["inventory"]["details"]=[prior]
            files=_render_files(self.row,{"profile":self.profile},self.base,self.ids)
            self.assertEqual({r["id"] for r in json.loads(files[LEDGER])["assets"]},{21,22,31,32})
    suite=unittest.defaultTestLoader.loadTestsFromTestCase(Tests)
    result=unittest.TextTestRunner(verbosity=2).run(suite)
    raise SystemExit(0 if result.wasSuccessful() and result.testsRun==7 else 1)
