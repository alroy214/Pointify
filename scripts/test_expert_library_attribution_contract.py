import copy
import unittest

from firebase_gallery_catalog import Unavailable
from expert_library_attribution_contract import expert_proof_commitment, verify_fresh_expert_proof, _stem
from render_creator_github_files import render_library_detail, render_public_cursor_library


class ExpertLibraryAttributionContractTest(unittest.TestCase):
    def fixture(self):
        png, profile, publication = '1'*64, '2'*64, '3'*64
        stem = _stem(publication, None, png, profile)
        revision = '4'*64
        expert = {'revision': revision, 'complete': True, 'rows': [{
            'row': {'kind': 'expert', 'stem': stem, 'publishedAt': None, 'caption': 'Expert'},
            'pngDigest': png, 'profileDigest': profile}]}
        proof = [{'publicationId': publication, 'stem': stem, 'sha256': png, 'profileSha256': profile,
                  'publishedAt': None, 'alias': '5'*32, 'name': 'actual_creator', 'generation': 100,
                  'sourceFence': '6'*64}]
        return expert, proof

    def test_exact_fresh_proof(self):
        expert, proof = self.fixture()
        committed = expert_proof_commitment(expert, proof)
        self.assertEqual(verify_fresh_expert_proof(expert, proof, committed, copy.deepcopy(expert),
                                                 copy.deepcopy(proof), committed), {proof[0]['stem']: proof[0]})

    def test_missing_duplicate_or_other_publication_even_same_content(self):
        expert, proof = self.fixture()
        for invalid in ([], proof + proof, [dict(proof[0], publicationId='7'*64)],
                        [dict(proof[0], sha256='8'*64)], [dict(proof[0], profileSha256='8'*64)]):
            with self.subTest(invalid=invalid), self.assertRaises(Unavailable):
                expert_proof_commitment(expert, invalid)

    def test_fresh_hidden_or_changed_owner_version_denied(self):
        expert, proof = self.fixture()
        committed = expert_proof_commitment(expert, proof)
        empty = dict(expert, rows=[])
        for fresh_e, fresh_p in ((empty, []), (expert, [dict(proof[0], name='old_moderated_name')]),
                                 (expert, [dict(proof[0], alias='9'*32)]),
                                 (expert, [dict(proof[0], generation=200)]),
                                 (expert, [dict(proof[0], sourceFence='0'*64)]),
                                 (dict(expert, revision='8'*64), proof)):
            with self.subTest(fresh=fresh_p), self.assertRaises(Unavailable):
                verify_fresh_expert_proof(expert, proof, committed, fresh_e, fresh_p,
                                          expert_proof_commitment(fresh_e, fresh_p))

    def test_extracted_detail_matches_preexisting_exact_bytes(self):
        expert, proof = self.fixture()
        row = expert['rows'][0]['row']
        stem = row['stem']
        prefix = 'https://github.com/alroy214/Pointify/releases/download/community-cursor-library/'
        expected = '\n\n'.join((
            '# Expert', 'Type: Expert', 'Sample cursor',
            f'<a href="{prefix}{stem}.png"><img src="{prefix}{stem}.png" alt="Expert cursor" width="260"></a>',
            f'[**Download image**]({prefix}{stem}.png) · [**Download cursor profile**]({prefix}{stem}.pointify)',
            '[Back to the cursor library](../README.md)'))+'\n'
        assets = {stem+'.png': '1'*64, stem+'.pointify': '2'*64}
        regular = {'revision': expert['revision'], 'complete': True, 'rows': []}
        self.assertEqual(render_library_detail(row, 'Expert', assets, {}), expected)
        files, stale, retired = render_public_cursor_library(regular=regular, expert=expert, public_assets=assets,
                                                            previous_stems=frozenset())
        self.assertEqual(files[f'docs/community-cursor-library/cursors/{stem}.md'], expected)
        self.assertEqual((stale, retired), ((), ()))
        regular_row = {'kind': 'vector', 'stem': 'cursor-'+'a'*64, 'publishedAt': None, 'caption': 'Vector'}
        regular_expected = expected.replace(stem, regular_row['stem']).replace('# Expert', '# Vector').replace(
            'Type: Expert', 'Type: Regular').replace('alt="Expert cursor"', 'alt="Vector cursor"')
        self.assertEqual(render_library_detail(regular_row, 'Regular', {}, {}), regular_expected)


    def test_opt_in_v2_bundle_rejects_downgrade_and_wrong_commitment(self):
        import io
        import json
        from hashlib import sha256
        from verify_public_cursor_library_workflow import _bundle, _MAGIC
        from library_release_assets import Unavailable as WireUnavailable
        def encode(value):
            return json.dumps(value, sort_keys=True, separators=(",", ":")).encode("ascii")
        png, profile = b'png fixture', b'profile fixture'
        p, q = sha256(png).hexdigest(), sha256(profile).hexdigest()
        stem = _stem('3'*64, None, p, q)
        row = {'row': {'kind':'expert', 'stem':stem, 'publishedAt':None, 'caption':'Expert'},
               'pngDigest':p, 'profileDigest':q}
        rev = sha256(encode({'expert':[row], 'vector':[]})).hexdigest()
        expert = {'revision':rev, 'complete':True, 'rows':[row]}
        regular = {'revision':rev, 'complete':True, 'rows':[]}
        proof = [{'publicationId':'3'*64, 'stem':stem, 'sha256':p, 'profileSha256':q, 'publishedAt':None,
                  'alias':'5'*32, 'name':'actual_creator', 'generation':100, 'sourceFence':'6'*64}]
        commit = expert_proof_commitment(expert, proof)
        assets = [{'file':stem+'.png', 'bytes':len(png), 'sha256':p},
                  {'file':stem+'.pointify', 'bytes':len(profile), 'sha256':q}]
        def wire(version, committed=commit, claimed=proof):
            m = {'schema':version, 'revision':rev, 'assets':assets}
            c = {'schema':version, 'revision':rev, 'regular':regular, 'expert':expert}
            if version == 2:
                m['expertProofCommitment'], c['expertProof'] = committed, claimed
            parts = [encode(m), encode(c)]
            return _MAGIC + b''.join(len(part).to_bytes(4,'big') + part for part in parts) + png + profile
        old = wire(1)
        self.assertEqual(len(_bundle(io.BytesIO(old).read, len(old), capture=True)[1]), 3)
        v2 = wire(2)
        self.assertEqual(_bundle(io.BytesIO(v2).read, len(v2), capture=True, expert_attribution=True)[1][3:],(proof,commit))
        for data, flag in [(old,True),(v2,False),(wire(2,'7'*64),True),
                           (wire(2,commit,[dict(proof[0], name='old')]),True)]:
            with self.subTest(flag=flag), self.assertRaises((WireUnavailable,Unavailable)):
                _bundle(io.BytesIO(data).read, len(data), capture=True, expert_attribution=flag)

    def test_existing_wrong_creator_corrected_only_exact_row(self):
        from refresh_managed_public_cursor_library import _repair_expert_detail, _repair_expert_index
        from library_release_assets import Unavailable as WriterUnavailable
        from render_creator_github_files import verified_expert_creator_link, LIBRARY_RELEASE
        expert, proof = self.fixture()
        row, stem = expert['rows'][0]['row'], proof[0]['stem']
        generic = render_library_detail(row, 'Expert', {}, {})
        old = generic.replace('Sample cursor', '[`wrong_legacy`](../creators/wrong_legacy/)')
        updated, host = _repair_expert_detail(row, old, {}, proof[0])
        self.assertEqual(host,'wrong_legacy')
        self.assertEqual(updated, generic.replace('Sample cursor', verified_expert_creator_link(proof[0])))
        self.assertNotIn('wrong_legacy', updated)
        with self.assertRaises(WriterUnavailable):
            _repair_expert_detail(row, old.replace('Type: Expert','Type: Regular'), {}, proof[0])
        regular = '## Regular\n\nUnrelated exact Regular bytes remain unchanged.\n\n'
        expert_index = ('## Expert\n\n'+f'| **[Expert](cursors/{stem}.md)** |\n| :---: |\n'
                        +f'| <a href="cursors/{stem}.md"><img src="{LIBRARY_RELEASE}{stem}.png"></a> |\n'
                        +'| [`wrong_legacy`](creators/wrong_legacy/) |\n'
                        +f'| [Download]({LIBRARY_RELEASE}{stem}.pointify) |\n')
        revised = _repair_expert_index(regular+expert_index,{stem:proof[0]},{stem:host})
        self.assertTrue(revised.startswith(regular))
        self.assertEqual(revised, regular+expert_index.replace('[`wrong_legacy`](creators/wrong_legacy/)', verified_expert_creator_link(proof[0])))
        with self.assertRaises(WriterUnavailable):
            _repair_expert_index(regular+expert_index.replace('wrong_legacy','ambiguous'),{stem:proof[0]},{stem:host})


if __name__ == '__main__':
    unittest.main()
