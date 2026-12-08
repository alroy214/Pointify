import unittest
from verify_candidates import (
    ENGINE, HOST, REQUIRED, read_members, verify_abi, verify_manifest, verify_signer,
)


class GateTests(unittest.TestCase):
    def test_signer_pin_and_multiple_signers(self):
        pin = "a" * 64
        one = "Number of signers: 1\nSigner #1 certificate SHA-256 digest: " + pin
        verify_signer(one, pin)
        with self.assertRaises(ValueError):
            verify_signer(one, "b" * 64)
        with self.assertRaises(ValueError):
            verify_signer(one.replace("signers: 1", "signers: 2"), pin)

    def test_preview_and_debug_are_rejected(self):
        badging = "package: name='" + HOST + "'\nsdkVersion:'29'\ntargetSdkVersion:'37'\n"
        verify_manifest(badging, HOST, 37)
        for invalid in [badging.replace(HOST, HOST + ".preview"), badging + "application-debuggable\n"]:
            with self.assertRaises(ValueError):
                verify_manifest(invalid, HOST, 37)

    def test_exact_dex_descriptors_and_access(self):
        lines = []
        for owner, entries in REQUIRED.items():
            lines.append("  Class descriptor  : '" + owner + "'")
            for name, descriptor, *flags in entries:
                lines.extend(["    name : '" + name + "'", "    type : '" + descriptor + "'",
                              "    access : 0x0019 (" + " ".join(flags) + ")"])
        dump = "\n".join(lines)
        verify_abi(read_members(dump))
        with self.assertRaises(ValueError):
            verify_abi(read_members(dump.replace("'isActive'", "'a'")))
        with self.assertRaises(ValueError):
            verify_abi(read_members(dump.replace("()Z", "()I")))
        with self.assertRaises(ValueError):
            verify_abi(read_members(dump.replace("PUBLIC STATIC", "PUBLIC")))

    def test_reference_or_missing_class_is_not_accepted(self):
        with self.assertRaises(ValueError):
            verify_abi(read_members("name : 'isActive'\ntype : '()Z'\naccess : 0x0009 (PUBLIC STATIC)"))


if __name__ == "__main__":
    unittest.main()
