"""Offline synthetic tests. Run with python3 -m unittest discover -s scripts -p test_gemini_patch_admission.py."""
from dataclasses import replace
from hashlib import sha256
import unittest

from gemini_patch_admission import Approval, BaseFile, Candidate, Rejected, admit

BASE = 'a' * 40
PATH = 'app/src/main/java/com/alroy/pointify/Example.kt'
OLD = b'alpha\nbeta\ngamma\n'
NEW = b'alpha\nupdated\ngamma\n'
APPROVAL = Approval('alroy214/Pointify', BASE, 'synthetic-1', 'refs/heads/review/gemini-synthetic-1',
                    ((PATH, BaseFile('100644', OLD)),))


def patch(path=PATH, body='@@ -1,3 +1,3 @@\n alpha\n-beta\n+updated\n gamma\n'):
    return ('diff --git a/' + path + ' b/' + path + '\n--- a/' + path + '\n+++ b/' + path + '\n' + body).encode('utf-8')


def proposal(raw=None, **overrides):
    result = {'repository': APPROVAL.repository, 'base_sha': BASE, 'task_id': APPROVAL.task_id,
              'target_ref': APPROVAL.target_ref, 'force': False, 'patch': patch() if raw is None else raw}
    result.update(overrides)
    return result


class AdmissionTests(unittest.TestCase):
    def reject(self, request, approval=APPROVAL, actual=BASE):
        with self.assertRaises(Rejected):
            admit(approval, request, observed_base=actual)

    def test_exact_text_and_identity_commitment(self):
        result = admit(APPROVAL, proposal(), observed_base=BASE)
        self.assertEqual(result, Candidate(APPROVAL.repository, BASE, APPROVAL.task_id, APPROVAL.target_ref,
                                          sha256(patch()).hexdigest(), ((PATH, sha256(OLD).hexdigest(), sha256(NEW).hexdigest()),)))
        self.assertNotIn(NEW.decode(), repr(result))

    def test_insertion_and_deletion_positions(self):
        cases = (('@@ -0,0 +1 @@\n+first\n', b'first\n' + OLD),
                 ('@@ -3,0 +4 @@\n+last\n', OLD + b'last\n'),
                 ('@@ -2 +1,0 @@\n-beta\n', b'alpha\ngamma\n'),
                 ('@@ -1,0 +2 @@\n+next\n@@ -3 +4 @@\n-gamma\n+last\n', b'alpha\nnext\nbeta\nlast\n'))
        for body, expected in cases:
            with self.subTest(body=body):
                result = admit(APPROVAL, proposal(patch(body=body)), observed_base=BASE)
                self.assertEqual(result.results[0][2], sha256(expected).hexdigest())

    def test_repo_task_base_ref_and_force_are_exact(self):
        for change in ({'repository': 'alroy214/BeatDrop'}, {'repository': 'alroy214/Vuelty'}, {'base_sha': 'b' * 40},
                       {'task_id': 'other'}, {'target_ref': 'refs/heads/main'}, {'target_ref': 'refs/heads/stable'},
                       {'target_ref': 'refs/tags/v1'}, {'force': True}, {'force': 0}, {'command': 'ignored'}):
            with self.subTest(change=change):
                self.reject(proposal(**change))
        self.reject(proposal(), actual='b' * 40)
        self.reject(proposal(), replace(APPROVAL, repository='alroy214/BeatDrop'))
        self.reject(proposal(), replace(APPROVAL, target_ref='refs/heads/main'))

    def test_no_traversal_control_sensitive_or_unapproved_path(self):
        paths = ('app/src/main/../java/Example.kt', 'app/src/main//java/Example.kt', '.github/workflows/ci.yml',
                 'scripts/tool.py', 'app/src/main/AndroidManifest.xml', 'app/src/main/java/SecretReader.kt',
                 'app/src/main/java/UpdateController.kt', 'app/src/main/java/SignRelease.kt',
                 'app/src/main/java/AuthStore.kt', 'app/src/main/java/FirebaseReader.kt',
                 'app/src/main/java/permissions/Example.kt', 'app/src/main/java/Example\u202e.kt')
        for path in paths:
            with self.subTest(path=path):
                self.reject(proposal(patch(path)), replace(APPROVAL, files=((path, BaseFile('100644', OLD)),)))
        self.reject(proposal(patch('app/src/main/java/Other.kt')))
        self.reject(proposal(), replace(APPROVAL, files=((PATH, BaseFile('120000', OLD)),)))
        self.reject(proposal(), replace(APPROVAL, files=((PATH, BaseFile('100755', OLD)),)))

    def test_no_structural_git_changes_or_unrecognized_metadata(self):
        valid = patch()
        header, rest = valid.split(b'\n', 1)
        for meta in (b'new file mode 100644', b'deleted file mode 100644', b'old mode 100644', b'new mode 120000',
                     b'rename from ' + PATH.encode(), b'copy from ' + PATH.encode(), b'GIT binary patch',
                     b'index 1234567..abcdef0 100755', b'index 1234567..abcdef0 100644', b'Binary files differ'):
            with self.subTest(meta=meta):
                self.reject(proposal(header + b'\n' + meta + b'\n' + rest))
        self.reject(proposal(valid.replace(('+++ b/' + PATH).encode(), b'+++ /dev/null')))
        self.reject(proposal(valid.replace(('--- a/' + PATH).encode(), b'--- /dev/null')))
        self.reject(proposal(valid + valid))

    def test_context_positions_counts_and_trailing_content_fail_closed(self):
        for raw in (patch().replace(b'-beta', b'-wrong'), patch().replace(b'+1,3', b'+2,3'),
                    patch().replace(b'-1,3', b'-1,4'), patch().replace(b' gamma\n', b''),
                    patch() + b'command arbitrary\n', patch()[:-1], patch().replace(b'updated', b'\x00'),
                    patch().replace(b'updated', b'\xff'), patch(body='@@ -1,3 +1,3 @@\n alpha\n beta\n gamma\n'),
                    patch(body='@@ -2 +2 @@\n-beta\n+beta\n'),
                    patch(body='@@ -2 +2 @@\n-beta\n+updated\n@@ -2 +2 @@\n-beta\n+other\n')):
            with self.subTest(raw=raw[:90]):
                self.reject(proposal(raw))

    def test_bounded_input_and_files(self):
        self.reject(proposal(patch().replace(b'updated', b'x' * 65536)))
        self.reject(proposal(), replace(APPROVAL, files=APPROVAL.files * 9))
        self.reject(proposal(), replace(APPROVAL, files=((PATH, BaseFile('100644', b'x' * (512 * 1024) + b'\n')),)))
        self.reject(proposal(), replace(APPROVAL, files=()))
        self.reject(proposal(), replace(APPROVAL, files=APPROVAL.files * 2))


if __name__ == '__main__':
    unittest.main()
