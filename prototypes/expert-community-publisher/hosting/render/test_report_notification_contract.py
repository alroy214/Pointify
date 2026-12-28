"""Synthetic fixtures only: no Firebase, GitHub calls or real report content."""

import copy
import unittest

from report_notification_contract import (
    DeliveryState,
    PrivateModerationScope,
    installation_request,
    issue_payload,
    valid_created_issue,
    valid_installation_scope,
)


SCOPE = PrivateModerationScope(1001, 2002, "fixture-owner", "fixture-moderation")
RECEIPT = "0123456789abcdef0123456789abcdef"


def valid_scope_response():
    return {
        "permissions": {"issues": "write", "metadata": "read"},
        "repositories": [{"id": 2002, "full_name": SCOPE.full_name, "private": True}],
    }


class ReportNotificationContractTests(unittest.TestCase):
    def test_scope_requires_distinct_safe_repository_and_exact_ids(self):
        for args in (
            (False, 2002, "fixture-owner", "fixture-moderation"),
            (1001, 0, "fixture-owner", "fixture-moderation"),
            (1001, 2002, "fixture-owner/other", "fixture-moderation"),
            (1001, 2002, "fixture-owner", "Pointify"),
            (1001, 2002, "fixture-owner", "another/repo"),
            (1001, 2002, "fixture-owner", "repo?query=secret"),
        ):
            with self.subTest(args=args), self.assertRaises(ValueError):
                PrivateModerationScope(*args)
        self.assertEqual(
            installation_request(SCOPE),
            {"repository_ids": [2002], "permissions": {"issues": "write"}},
        )

    def test_only_exact_private_single_repo_write_permitted(self):
        self.assertTrue(valid_installation_scope(valid_scope_response(), SCOPE))
        for changed in (
            {"permissions": {"issues": "read"}},
            {"permissions": {"issues": "write", "contents": "write"}},
            {"permissions": {"issues": "write", "actions": "write"}},
            {"repositories": []},
            {"repositories": [{"id": 2002, "full_name": SCOPE.full_name, "private": False}]},
            {"repositories": [{"id": 2003, "full_name": SCOPE.full_name, "private": True}]},
            {"repositories": [{"id": 2002, "full_name": "other-owner/other", "private": True}]},
            {"repositories": [{"id": 2002, "full_name": SCOPE.full_name}]},
            {"repositories": valid_scope_response()["repositories"] * 2},
        ):
            with self.subTest(changed=changed):
                response = valid_scope_response()
                response.update(changed)
                self.assertFalse(valid_installation_scope(response, SCOPE))

    def test_payload_is_minimal_and_reserved_only(self):
        expected = {
            "title": "New Pointify community report",
            "body": "A new Pointify community report is available for owner review.\n\n"
                    f"Notification reference: \x60{RECEIPT}\x60",
            "assignees": ["fixture-owner"],
        }
        self.assertEqual(issue_payload(SCOPE, RECEIPT, DeliveryState.RESERVED), expected)
        self.assertIsNone(issue_payload(SCOPE, RECEIPT, DeliveryState.DELIVERED))
        self.assertIsNone(issue_payload(SCOPE, RECEIPT, DeliveryState.UNKNOWN))
        self.assertIsNone(issue_payload(SCOPE, RECEIPT, "reserved"))
        for invalid in ("reporter@example.com", "../path", "uid:private", RECEIPT + "a"):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                issue_payload(SCOPE, invalid, DeliveryState.RESERVED)

    def test_issue_readback_checks_exact_repository_and_owner_assignment(self):
        response = issue_payload(SCOPE, RECEIPT, DeliveryState.RESERVED)
        response.update({
            "number": 47,
            "repository_url": SCOPE.repository_url,
            "html_url": f"https://github.com/{SCOPE.full_name}/issues/47",
            "assignees": [{"login": SCOPE.owner}],
        })
        self.assertTrue(valid_created_issue(response, SCOPE, RECEIPT))
        for changed in (
            {"repository_url": "https://api.github.com/repos/fixture-owner/Pointify"},
            {"html_url": "https://github.com/fixture-owner/Pointify/issues/47"},
            {"number": True},
            {"body": "wrong notification reference"},
            {"title": "wrong title"},
            {"assignees": []},
            {"assignees": [{"login": "another-user"}]},
            {"assignees": [{"login": SCOPE.owner}, {"login": "another-user"}]},
        ):
            with self.subTest(changed=changed):
                modified = copy.deepcopy(response)
                modified.update(changed)
                self.assertFalse(valid_created_issue(modified, SCOPE, RECEIPT))


if __name__ == "__main__":
    unittest.main()
