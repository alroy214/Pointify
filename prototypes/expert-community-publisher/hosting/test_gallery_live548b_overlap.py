"""Focused synthetic regressions of the live548b / v10b overlap only."""
from io import BytesIO
from itertools import combinations
import os
from time import monotonic
import unittest
from unittest.mock import Mock, patch

from creator_guest_transport_scope import RECEIPT_MASK, REVERSE_MASK
from firestore_server import Firestore, FirestoreError, gallery_deadline_scope
import render_wsgi as runtime
import test_creator_guest_pinned_transport as pinned

PROJECT = "pointify-community-preview"
SERVICE = runtime._PREVIEW_RENDER | {
    "POINTIFY_V2_PUBLICATION_API": "1", "GOOGLE_CLOUD_PROJECT": PROJECT,
    "POINTIFY_REGULAR_FINALIZE_ENABLED": "1",
}
GUEST = {
    runtime._CREATOR_GUEST_RUNTIME: "1", runtime._EXPERT_CREATOR_SOURCE_ALIAS: "1",
    runtime._CREATOR_PINNED_PORTFOLIO: "1", runtime._REGULAR_CREATOR_SHARE: "1",
}
CREATOR_PATH = "/api/expert/v2/creator/" + "a" * 32 + "/regular/latest"
CLIENT_PATH = "/api/expert/v2/jobs/" + "1" * 64


def worker(_, start):
    start("200 OK", [])
    return [b"fixture"]


def request(app, path):
    status = []
    body = b"".join(app({"PATH_INFO": path, "REQUEST_METHOD": "GET",
                        "wsgi.input": BytesIO(), "CONTENT_LENGTH": "0"},
                       lambda result, _: status.append(result)))
    return status[0], body


class Live548bOverlapTest(unittest.TestCase):
    def setUp(self):
        for target in ("socket.create_connection", "socket.getaddrinfo", "firestore_server.urlopen"):
            p = patch(target, side_effect=AssertionError("offline fixture attempted network"))
            self.addCleanup(p.stop)
            p.start()

    def test_constructor_authority_modes_are_mutually_exclusive(self):
        deadline = monotonic() + 10
        token = Mock(side_effect=AssertionError("credential supplier called"))
        scopes = {
            "creator": dict(read_deadline=deadline, catalog_read_time=True, creator_guest_alias="a"*32),
            "catalog": dict(read_deadline=deadline, catalog_read_time=True, catalog_snapshot=True),
            "outcome": dict(downstream_outcome_key="b"*64, downstream_outcome_deadline=deadline),
            "erasure": dict(gallery_erasure_uid="synthetic_owner", gallery_erasure_deadline=deadline),
        }
        for name, scope in scopes.items():
            with self.subTest(single=name):
                client = Firestore(PROJECT, oauth_token=token, **scope)
                self.assertIs(client.token, token)
        for one, two in combinations(scopes, 2):
            with self.subTest(pair=(one,two)):
                with self.assertRaises(ValueError):
                    Firestore(PROJECT, oauth_token=token, **(scopes[one] | scopes[two]))
        token.assert_not_called()

    def test_guest_catalog_and_erasure_ambient_denied_before_credentials_or_network(self):
        deadline = monotonic() + 10
        token = Mock(side_effect=AssertionError("credential supplier called"))
        guest = Firestore(PROJECT, oauth_token=token, creator_guest_alias="a"*32,
                          read_deadline=deadline, catalog_read_time=True)
        catalog = Firestore(PROJECT, oauth_token=token, catalog_snapshot=True,
                            read_deadline=deadline, catalog_read_time=True)
        erasure = Firestore(PROJECT, oauth_token=token, gallery_erasure_uid="synthetic_owner",
                            gallery_erasure_deadline=deadline)
        with gallery_deadline_scope(deadline):
            for client in (guest,catalog):
                with self.assertRaises(FirestoreError) as ctx:
                    client.request("POST", ":commit", {"transaction":"fixture","writes":[]})
                self.assertEqual(ctx.exception.code, "READ_SCOPE")
            with self.assertRaises(FirestoreError) as ctx:
                erasure.request("POST", ":beginTransaction", {"options": {"readWrite": {}}})
            self.assertEqual(ctx.exception.code, "WRITE_SCOPE")
        token.assert_not_called()

    def test_default_off_direct_preserves_live_pinned_portfolio_and_share(self):
        with (patch.dict(os.environ, SERVICE | GUEST, clear=True),
              patch("render_wsgi.enabled", return_value=True),
              patch("render_wsgi.staged_worker", return_value=worker),
              patch("creator_portfolio_guest.make_creator_guest_wsgi", return_value=worker) as mount,
              patch("preview_mount.adc_supplier") as adc):
            app=runtime.create_app()
            mount.assert_called_once()
            self.assertIs(mount.call_args.kwargs["enable_source_alias"],True)
            self.assertIs(mount.call_args.kwargs["enable_regular_share"],True)
            client=mount.call_args.kwargs["portfolio_db_factory"]("a"*32,monotonic()+10)
            self.assertEqual(client.creator_guest_alias,"a"*32)
            self.assertTrue(client.catalog_read_time)
            self.assertIsNotNone(client.creator_guest_dependencies)
            self.assertEqual(request(app,CREATOR_PATH),("200 OK",b"fixture"))
            adc.assert_not_called()

    def test_direct_requested_conflicts_fail_closed_without_legacy_mount_or_sender(self):
        for flag in (runtime._CREATOR_GUEST_RUNTIME, runtime._LIBRARY_RUNTIME,
                     runtime._CATALOG_RUNTIME, runtime._SENDER_RUNTIME, "POINTIFY_GALLERY_DOWNLOADS_ENABLED"):
            with (self.subTest(flag=flag), patch.dict(os.environ, SERVICE | {
                    runtime._DIRECT_REGULAR_GALLERY_RUNTIME:"1",flag:"1"},clear=True),
                  patch("render_wsgi.enabled",return_value=True),
                  patch("render_wsgi.staged_worker",return_value=worker),
                  patch("preview_mount.adc_supplier") as adc,
                  patch("creator_portfolio_guest.make_creator_guest_wsgi") as mount,
                  patch("gallery_event_app_sender.configured_gallery_event_sender") as sender,
                  patch("preview_mount.make_client_wsgi") as client):
                app=runtime.create_app(creator_guest_configured=True,catalog_snapshot_configured=True)
                for path in (CREATOR_PATH,CLIENT_PATH,runtime.CATALOG_TOP_THREE,runtime.LIBRARY_PATHS[0]):
                    self.assertEqual(request(app,path)[0],"404 Not Found")
                mount.assert_not_called();sender.assert_not_called();client.assert_not_called();adc.assert_not_called()

    def test_valid_direct_gateway_never_mounts_legacy_creator_or_sender(self):
        # The remaining pinned/share switches alone cannot implicitly enable the old route.
        config=SERVICE | {runtime._DIRECT_REGULAR_GALLERY_RUNTIME:"1",
                          runtime._CREATOR_PINNED_PORTFOLIO:"1",runtime._REGULAR_CREATOR_SHARE:"1",
                          runtime._EXPERT_CREATOR_SOURCE_ALIAS:"1"}
        with (patch.dict(os.environ,config,clear=True),patch("render_wsgi.enabled",return_value=True),
              patch("render_wsgi.staged_worker",return_value=worker),
              patch("preview_mount.adc_supplier") as adc,
              patch("creator_portfolio_guest.make_creator_guest_wsgi") as mount,
              patch("gallery_event_app_sender.configured_gallery_event_sender") as sender,
              patch("preview_mount.make_client_wsgi",return_value=worker) as client):
            app=runtime.create_app(creator_guest_configured=True,catalog_snapshot_configured=True)
            self.assertEqual(request(app,CREATOR_PATH)[0],"404 Not Found")
            self.assertEqual(request(app,CLIENT_PATH),("200 OK",b"fixture"))
            client.assert_called_once()
            self.assertEqual(client.call_args.kwargs,{"worker":None,"firebase_direct":True})
            mount.assert_not_called();sender.assert_not_called()
            adc.assert_called_once()  # factory mock only; no actual ADC or network.

    def test_live_pinned_native_positive_attests_masked_reverse_and_receipt(self):
        fixture=pinned.PinnedGuestTransportTest()
        db,alias,original=fixture.fixture()
        baseline=fixture.get(original,alias,"regular/latest")
        self.assertEqual(baseline[0],"200 OK")
        before=dict(db.rows)
        wire,state=fixture._wire(db)
        with patch("firestore_server.urlopen",side_effect=wire):
            actual=fixture.get(fixture._app(db),alias,"regular/latest")
        self.assertEqual(actual,baseline)
        self.assertEqual(db.rows,before)
        masks={tuple(body.get("mask",{}).get("fieldPaths",[])) for _,body in state["calls"]}
        self.assertIn(REVERSE_MASK,masks)
        self.assertIn(RECEIPT_MASK,masks)
        self.assertTrue(all("readTime" in body for _,body in state["calls"][1:]))
