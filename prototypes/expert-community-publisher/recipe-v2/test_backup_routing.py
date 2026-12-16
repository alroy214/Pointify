import unittest

from backup_routing import Route, route_request
from publication_limits import LimitReached
from render_lease import Provider


class RoutingTest(unittest.TestCase):
    def test_primary_does_not_wait_in_backup_queue(self):
        result = route_request(Route.NEW, 0, 0, 0,
                               verified_email=True, primary_available=True, backup_ready=False)
        self.assertEqual(result.route, Route.NEW)
        self.assertIs(result.reservation.provider, Provider.PRIMARY)

    def test_queued_backup_stays_queued_even_if_primary_returns(self):
        queued = route_request(Route.NEW, 4, 30, 20,
                               verified_email=True, primary_available=False, backup_ready=False)
        self.assertEqual(queued.route, Route.BACKUP_QUEUED)
        self.assertIsNone(queued.reservation)
        waiting = route_request(queued.route, 4, 30, 20,
                                verified_email=True, primary_available=True, backup_ready=False)
        self.assertEqual(queued, waiting)
        started = route_request(queued.route, 4, 30, 20,
                                verified_email=True, primary_available=True, backup_ready=True)
        self.assertIs(started.reservation.provider, Provider.BACKUP)
        self.assertEqual(started.reservation.render_day, 31)

    def test_failed_primary_does_not_charge_request_again(self):
        started = route_request(Route.NEW, 25, 200, 200, verified_email=True,
                                primary_available=True, backup_ready=True,
                                request_already_charged=True, must_fail_over=True)
        self.assertIs(started.reservation.provider, Provider.BACKUP)
        self.assertEqual(started.reservation.account_day, 25)
        self.assertEqual(started.reservation.render_day, 201)

    def test_backup_cannot_ignore_global_cap(self):
        with self.assertRaises(LimitReached):
            route_request(Route.BACKUP_QUEUED, 48, 500, 200,
                          verified_email=True, primary_available=False, backup_ready=True)
