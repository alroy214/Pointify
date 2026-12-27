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


if __name__ == '__main__':
    unittest.main()
