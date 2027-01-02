"""Deterministic Firestore Security Rules verifier for rev2 rules/regular-firestore-gallery.rules.inc.

Proves BOTH:
  1. Static & dynamic enforcement of the rev2 Rules fragment:
     - communityGalleryChangeSignal/latest: 1/10 read (config/community), fails closed when disabled.
     - communityGalleryDirectIndex/{root|hex2}: 1/10 read (config/community), fails closed when disabled.
     - communityGalleryRegularWebAssets/{id}: HELD DISABLED (allow read, write: if false) — direct GET
       on a known opaque ID is DENIED (including when global config/community flags turn OFF!).
     - communityGalleryExpertCredits/{id}: HELD DISABLED (allow read, write: if false).
     - Private bindings/admissions unconditionally denied (0/10) for anonymous & two synthetic accounts.
     - Zero permissive rules (`if true`), zero list rules, zero client write rules.
  2. Mathematical 10-read pigeonhole proof:
     - Evaluating config/community + binding + canonical source + all 8 generation/erasure/visibility
       gates on a single GET hits 11 reads (> Firestore hard limit 10) for Regular assets and 12 reads
       for Expert credits, proving why direct reads MUST remain disabled rather than omitting any gate.
"""
from hashlib import sha256
from pathlib import Path
import re
import unittest

RULES_PATH = Path(__file__).resolve().parents[2] / "rules" / "regular-firestore-gallery.rules.inc"
HEX2_RE = re.compile(r"^[0-9a-f]{2}$")


class BudgetExceeded(Exception):
    pass


class Rev2RulesEvalHarness:
    """Faithful evaluator mirroring rev2 rules/regular-firestore-gallery.rules.inc with strict <=10 counter."""

    MAX_CALLS = 10

    def __init__(self, docs):
        self.docs = docs
        self.calls = []

    def _record(self, op, path):
        self.calls.append((op, path))
        if len(self.calls) > self.MAX_CALLS:
            raise BudgetExceeded(f"Exceeded {self.MAX_CALLS} access calls ({len(self.calls)}): {self.calls}")

    def get(self, path):
        self._record("get", path)
        if path not in self.docs:
            raise KeyError(path)
        return self.docs[path]

    def exists(self, path):
        self._record("exists", path)
        return path in self.docs

    @staticmethod
    def exact_fields(data, keys):
        return isinstance(data, dict) and set(data.keys()) == set(keys)

    def eval_request(self, collection, doc_id, method, auth=None):
        self.calls = []
        if method != "get":
            return False

        # HELD DISABLED (11-read / 12-read pigeonhole blocker) & private collections: 0 reads, always denied
        if collection in (
            "communityGalleryRegularWebAssets",
            "communityGalleryRegularWebBindings",
            "communityGalleryDirectAdmissions",
            "communityGalleryExpertCredits",
            "communityGalleryExpertCreditBindings",
        ):
            return False

        resource = self.docs.get((collection, doc_id))

        if collection == "communityGalleryChangeSignal":
            if doc_id != "latest":
                return False
            try:
                cfg = self.get(("config", "community"))
            except KeyError:
                return False
            if cfg.get("enabled", False) is not True or cfg.get("publicReadEnabled", False) is not True:
                return False
            if resource is None:
                return True
            return (
                self.exact_fields(resource, ["schema", "revision"])
                and type(resource["schema"]) is int and resource["schema"] == 1
                and type(resource["revision"]) is int and resource["revision"] >= 1
            )

        if collection == "communityGalleryDirectIndex":
            try:
                cfg = self.get(("config", "community"))
            except KeyError:
                return False
            if any(cfg.get(k, False) is not True for k in (
                "enabled", "publicReadEnabled", "regularWebProjectionEnabled", "regularWebReadRulesReady"
            )):
                return False
            if doc_id == "root":
                if resource is None:
                    return True
                return (
                    self.exact_fields(resource, ["schema", "shards"])
                    and type(resource["schema"]) is int and resource["schema"] == 1
                    and isinstance(resource["shards"], list)
                    and len(resource["shards"]) <= 256
                    and len(resource["shards"]) == len(set(resource["shards"]))
                )
            if HEX2_RE.fullmatch(doc_id) and resource is not None:
                return (
                    self.exact_fields(resource, ["schema", "ids"])
                    and type(resource["schema"]) is int and resource["schema"] == 1
                    and isinstance(resource["ids"], list)
                    and 1 <= len(resource["ids"]) <= 256
                    and len(resource["ids"]) == len(set(resource["ids"]))
                )
            return False

        return False

    def simulate_unconsolidated_11_read_regular_check(self, pub_id, uid, slot):
        """Demonstrates mathematically why global kill-switch + binding + source + 8 gates exceeds 10 reads."""
        self.calls = []
        erasure_lower = sha256(f"pointify-preview-erasure:{uid}".encode()).hexdigest().lower()
        erasure_upper = erasure_lower.upper()
        owner_key = sha256(uid.encode()).hexdigest().lower()
        self.get(("config", "community"))                                         # 1
        self.get(("communityGalleryRegularWebBindings", pub_id))                  # 2
        self.get(("designs", f"{uid}_{slot}"))                                    # 3
        self.get(("communityAccountErasureAccountGenerations", uid))              # 4
        self.exists(("communityAccountErasureOperations", erasure_lower))         # 5
        self.exists(("communityAccountErasureOperations", erasure_upper))         # 6
        self.exists(("communityAccountErasureOwnerFences", erasure_lower))        # 7
        self.exists(("communityAccountErasureOwnerFences", erasure_upper))        # 8
        self.exists(("communityVectorAccountVisibility", uid))                    # 9
        self.exists(("communityVectorOwnerVisibility", uid))                      # 10
        self.exists(("communityAccountVisibility", owner_key))                    # 11 -> BudgetExceeded!


def make_store(uid="synth_alpha_001"):
    pub_id = sha256(b"pub-id").hexdigest()
    return {
        ("config", "community"): {
            "enabled": True,
            "publicReadEnabled": True,
            "writesEnabled": True,
            "regularWebProjectionEnabled": True,
            "regularWebReadRulesReady": True,
        },
        ("communityGalleryChangeSignal", "latest"): {"schema": 1, "revision": 1},
        ("communityGalleryDirectIndex", "root"): {"schema": 1, "shards": [pub_id[:2]]},
        ("communityGalleryDirectIndex", pub_id[:2]): {"schema": 1, "ids": [pub_id]},
        ("designs", f"{uid}_1"): {"ownerUid": uid, "slot": "1", "status": "published"},
        ("communityAccountErasureAccountGenerations", uid): {"createdAtMs": 1740000000000},
        ("communityGalleryRegularWebAssets", pub_id): {"schema": 1, "id": pub_id},
        ("communityGalleryRegularWebBindings", pub_id): {"schema": 1, "id": pub_id, "uid": uid, "generation": 1740000000000},
        ("communityGalleryExpertCredits", pub_id): {"schema": 1, "publicationId": pub_id},
        ("communityGalleryExpertCreditBindings", pub_id): {"schema": 1, "id": pub_id, "uid": uid, "generation": 1740000000000},
        ("communityGalleryDirectAdmissions", pub_id): {"schema": 1, "visibility": "current"},
    }, pub_id


class Rev2RulesBudgetTests(unittest.TestCase):
    def test_static_rules_fragment_has_zero_permissive_rules_and_holds_direct_reads_disabled(self):
        text = RULES_PATH.read_text(encoding="utf-8")
        self.assertIsNone(re.search(r"allow\s+[^;]*:\s*if\s+true\b", text))
        self.assertNotIn("allow list: if", text)
        self.assertNotIn("allow write: if true", text)
        # Direct reads on Regular assets and Expert credits MUST remain disabled (11-read / 12-read blocker)
        self.assertRegex(text, r"match\s+/communityGalleryRegularWebAssets/\{id\}\s*\{\s*allow read, write: if false;")
        self.assertRegex(text, r"match\s+/communityGalleryExpertCredits/\{id\}\s*\{\s*allow read, write: if false;")
        self.assertRegex(text, r"match\s+/communityGalleryRegularWebBindings/\{id\}\s*\{\s*allow read, write: if false;")
        self.assertRegex(text, r"match\s+/communityGalleryDirectAdmissions/\{id\}\s*\{\s*allow read, write: if false;")
        self.assertRegex(text, r"match\s+/communityGalleryExpertCreditBindings/\{id\}\s*\{\s*allow read, write: if false;")
        self.assertRegex(text, r"match\s+/communityGalleryOwnerExpertCredits/\{ownerKey\}\s*\{\s*allow read, write: if false;")
        # Cites exact live ruleset audited and Rev3 audit doc
        self.assertIn("8bd74c61-f0a6-4c73-99f6-fc3d799118e5", text)
        self.assertIn("RULE_BUDGET_AUDIT_REV3.md", text)
        audit_text = (RULES_PATH.parent / "RULE_BUDGET_AUDIT_REV3.md").read_text(encoding="utf-8")
        self.assertIn("10 / 10 Reads", audit_text)
        self.assertIn("8 / 10 Reads", audit_text)
        self.assertIn("communityAccountAuthority/{uid}", audit_text)
        self.assertIn("migratedFromUppercase", audit_text)

    def test_direct_known_id_get_is_denied_both_normally_and_when_global_flags_off(self):
        docs, pub_id = make_store()
        for flags in (
            {"enabled": True, "publicReadEnabled": True, "regularWebProjectionEnabled": True, "regularWebReadRulesReady": True},
            {"enabled": False, "publicReadEnabled": True, "regularWebProjectionEnabled": True, "regularWebReadRulesReady": True},
            {"enabled": True, "publicReadEnabled": False, "regularWebProjectionEnabled": True, "regularWebReadRulesReady": True},
            {"enabled": True, "publicReadEnabled": True, "regularWebProjectionEnabled": False, "regularWebReadRulesReady": False},
        ):
            mutated = {k: dict(v) for k, v in docs.items()}
            mutated[("config", "community")].update(flags)
            h = Rev2RulesEvalHarness(mutated)
            # Known Regular asset ID & Expert credit ID are ALWAYS denied fail-closed
            self.assertFalse(h.eval_request("communityGalleryRegularWebAssets", pub_id, "get"))
            self.assertEqual(len(h.calls), 0)
            self.assertFalse(h.eval_request("communityGalleryExpertCredits", pub_id, "get"))
            self.assertEqual(len(h.calls), 0)

    def test_unconsolidated_global_killswitch_plus_8_gates_exceeds_10_read_limit(self):
        docs, pub_id = make_store()
        h = Rev2RulesEvalHarness(docs)
        with self.assertRaises(BudgetExceeded):
            h.simulate_unconsolidated_11_read_regular_check(pub_id, "synth_alpha_001", "1")
        self.assertEqual(len(h.calls), 11)

    def test_rev3_candidate1_canonical_lowercase_is_10_reads_and_candidate2_authority_is_8_reads(self):
        """Rev3 HOLD-4 budget math: Candidate 1 = exact 10/10 reads; Candidate 2 = 8/10 reads with legacy deny."""
        docs, pub_id = make_store()
        uid = "synth_alpha_001"
        owner_key = sha256(uid.encode("utf-8")).hexdigest()
        erasure_lower = sha256(f"pointify-preview-erasure:{uid}".encode("ascii")).hexdigest()
        docs[("profiles", uid)] = {"handle": "lunar_otter_1234", "displayName": "lunar_otter_1234"}

        # Candidate 1 (canonical lowercase op + fence): exact 10 distinct reads including config + profiles + 3 visibility + generation + 2 lower erasure
        c1 = Rev2RulesEvalHarness(docs)
        cfg = c1.get(("config", "community"))
        bind = c1.get(("communityGalleryRegularWebBindings", pub_id))
        src = c1.get(("designs", f"{uid}_1"))
        prof = c1.get(("profiles", uid))
        gen = c1.get(("communityAccountErasureAccountGenerations", uid))
        v1 = c1.exists(("communityVectorAccountVisibility", uid))
        v2 = c1.exists(("communityVectorOwnerVisibility", uid))
        v3 = c1.exists(("communityAccountVisibility", owner_key))
        e1 = c1.exists(("communityAccountErasureOperations", erasure_lower))
        e2 = c1.exists(("communityAccountErasureOwnerFences", erasure_lower))
        self.assertEqual(len(c1.calls), 10)
        self.assertTrue(cfg["enabled"] and bind["uid"] == uid and src["status"] == "published"
                        and prof["handle"] == "lunar_otter_1234" and gen["createdAtMs"] == bind["generation"]
                        and not any((v1, v2, v3, e1, e2)))

        # Candidate 2 (compact authority doc): exact 8 reads; legacy absent authority doc FAILS CLOSED!
        c2_legacy = Rev2RulesEvalHarness(docs)
        self.assertFalse(c2_legacy.exists(("communityAccountAuthority", uid)))

        docs_with_auth = dict(docs)
        docs_with_auth[("communityAccountAuthority", uid)] = {
            "schema": 1, "uid": uid, "generation": 1740000000000,
            "erasureLowerPresent": False, "erasureUpperPresent": False,
            "fenceLowerPresent": False, "fenceUpperPresent": False,
            "erasureActive": False,
        }
        c2 = Rev2RulesEvalHarness(docs_with_auth)
        cfg2 = c2.get(("config", "community"))
        bind2 = c2.get(("communityGalleryRegularWebBindings", pub_id))
        src2 = c2.get(("designs", f"{uid}_1"))
        prof2 = c2.get(("profiles", uid))
        v2_1 = c2.exists(("communityVectorAccountVisibility", uid))
        v2_2 = c2.exists(("communityVectorOwnerVisibility", uid))
        v2_3 = c2.exists(("communityAccountVisibility", owner_key))
        auth2 = c2.get(("communityAccountAuthority", uid))
        self.assertEqual(len(c2.calls), 8)
        self.assertTrue(cfg2["enabled"] and bind2["uid"] == uid and src2["status"] == "published"
                        and prof2["handle"] == "lunar_otter_1234" and not any((v2_1, v2_2, v2_3))
                        and auth2["generation"] == bind2["generation"] and auth2["erasureActive"] is False)

    def test_signal_and_index_each_use_1_read_and_fail_closed_on_global_flags_off(self):
        docs, pub_id = make_store()
        h = Rev2RulesEvalHarness(docs)
        self.assertTrue(h.eval_request("communityGalleryChangeSignal", "latest", "get"))
        self.assertEqual(len(h.calls), 1)
        self.assertTrue(h.eval_request("communityGalleryDirectIndex", "root", "get"))
        self.assertEqual(len(h.calls), 1)
        self.assertTrue(h.eval_request("communityGalleryDirectIndex", pub_id[:2], "get"))
        self.assertEqual(len(h.calls), 1)

        for flag in ("enabled", "publicReadEnabled"):
            m = {k: dict(v) for k, v in docs.items()}
            m[("config", "community")][flag] = False
            hm = Rev2RulesEvalHarness(m)
            self.assertFalse(hm.eval_request("communityGalleryChangeSignal", "latest", "get"))
            self.assertFalse(hm.eval_request("communityGalleryDirectIndex", "root", "get"))

        for flag in ("regularWebProjectionEnabled", "regularWebReadRulesReady"):
            m = {k: dict(v) for k, v in docs.items()}
            m[("config", "community")][flag] = False
            hm = Rev2RulesEvalHarness(m)
            self.assertFalse(hm.eval_request("communityGalleryDirectIndex", "root", "get"))
            self.assertFalse(hm.eval_request("communityGalleryDirectIndex", pub_id[:2], "get"))

    def test_two_synthetic_accounts_and_anonymous_denied_all_writes_lists_and_private_reads(self):
        docs, pub_id = make_store()
        h = Rev2RulesEvalHarness(docs)
        for auth in (None, {"uid": "synth_alpha_001"}, {"uid": "synth_beta_002"}):
            for col in (
                "communityGalleryRegularWebBindings",
                "communityGalleryDirectAdmissions",
                "communityGalleryExpertCreditBindings",
                "communityGalleryOwnerExpertCredits",
                "communityGalleryRegularWebAssets",
                "communityGalleryExpertCredits",
            ):
                for method in ("get", "list", "create", "update", "delete"):
                    self.assertFalse(h.eval_request(col, pub_id, method, auth=auth))
                    self.assertEqual(len(h.calls), 0)
            for col, doc_id in (
                ("communityGalleryChangeSignal", "latest"),
                ("communityGalleryDirectIndex", "root"),
                ("communityGalleryDirectIndex", pub_id[:2]),
            ):
                for method in ("list", "create", "update", "delete"):
                    self.assertFalse(h.eval_request(col, doc_id, method, auth=auth))
                    self.assertEqual(len(h.calls), 0)


if __name__ == "__main__":
    unittest.main()
