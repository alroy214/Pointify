"""Dependency-injected CI checks; no live host, account, clock or global flag is modified."""
import unittest
from unittest.mock import Mock, call

from backup_routing import Route, route_request
from render_lease import Provider


def route_ci_request(job_id, primary, backup, authoritative, confirm_expired):
    """Exercise provider transport decisions against a scripted durable lease."""
    try:
        response = primary(job_id)
    except TimeoutError:
        response = 503
    if response != 503:
        return response
    state = authoritative(job_id)
    if state == "ready":
        return 200
    if state == "primary_active" and not confirm_expired(job_id):
        return 202
    next_route = route_request(Route.NEW, 1, 1, 1, verified_email=True,
                               primary_available=False, backup_ready=True,
                               request_already_charged=True, must_fail_over=True)
    assert next_route.route is Route.BACKUP_QUEUED
    assert next_route.reservation.provider is Provider.BACKUP
    return backup(job_id)


class ProviderFailureTest(unittest.TestCase):
    def test_primary_success_does_not_touch_backup(self):
        primary, backup, current, expired = [Mock() for _ in range(4)]
        primary.return_value = 200
        self.assertEqual(route_ci_request("same-id", primary, backup, current, expired), 200)
        primary.assert_called_once_with("same-id")
        backup.assert_not_called()
        current.assert_not_called()

    def test_503_and_timeout_keep_same_identifier_and_only_backup_once(self):
        for failure in (503, TimeoutError()):
            with self.subTest(failure=failure):
                primary, backup, current, expired = [Mock() for _ in range(4)]
                if isinstance(failure, Exception):
                    primary.side_effect = failure
                else:
                    primary.return_value = failure
                current.return_value = "primary_active"
                expired.return_value = True
                backup.return_value = 200
                self.assertEqual(route_ci_request("same-id", primary, backup, current, expired), 200)
                for target in (primary, current, expired, backup):
                    self.assertEqual(target.call_args_list, [call("same-id")])

    def test_timeout_checks_for_already_committed_output_or_live_lease(self):
        for state, response in (("ready", 200), ("primary_active", 202)):
            with self.subTest(state=state):
                primary, backup, current, expired = [Mock() for _ in range(4)]
                primary.side_effect = TimeoutError
                current.return_value = state
                expired.return_value = False
                self.assertEqual(route_ci_request("same-id", primary, backup, current, expired), response)
                backup.assert_not_called()


if __name__ == "__main__":
    unittest.main()
