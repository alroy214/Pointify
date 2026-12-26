#!/usr/bin/env python3
"""Stage the Android client-only Firebase configuration, never an admin credential."""
import json
import os
from pathlib import Path
import re
import sys

ASSET = "pointify-community-preview.json"
FIXED = {
    "projectId": "pointify-community-preview",
    "appId": "1:124314541334:android:84676963672f6145518437",
    "senderId": "124314541334",
}


NATIVE_VISIBILITY_ORIGIN = "https://pointify-expert-preview-backup.onrender.com"


def make_client_config(
    value, spark_presets=None, publication_origin=None, recipe_queue=None,
    native_visibility_origin=None, named_cursor_profiles=None,
    firestore_expert_visibility=None, firestore_expert_image_paging=None,
    regular_publication=None, regular_finalize=None, expert_creator_source_alias=None,
):
    if not value or len(value) > 4096:
        raise ValueError("Missing or oversized Preview Android client configuration")
    candidate = json.loads(value)
    allowed = set(FIXED) | {"apiKey", "webClientId"}
    if type(candidate) is not dict or any(k not in allowed for k in candidate):
        raise ValueError("Unexpected Preview client configuration fields")
    if any(candidate.get(k) != v for k, v in FIXED.items()):
        raise ValueError("Expected the registered Pointify Android Preview")
    key, web_id = candidate.get("apiKey"), candidate.get("webClientId")
    if not isinstance(key, str) or not re.fullmatch(r"AIza[A-Za-z0-9_-]{35}", key):
        raise ValueError("Expected a Firebase client API key")
    if web_id is not None and (
        not isinstance(web_id, str)
        or not re.fullmatch(r"124314541334-[A-Za-z0-9_-]+\.apps\.googleusercontent\.com", web_id)
    ):
        raise ValueError("Expected a Google sign-in client from the Preview project")
    result = {**candidate, "enableAccountBackup": True, "enableExpertMedia": False}
    if spark_presets:
        if len(spark_presets) > 1024:
            raise ValueError("Oversized Spark preset list")
        refs = json.loads(spark_presets)
        if type(refs) is not list or not 1 <= len(refs) <= 8 or any(
            type(ref) is not str or not re.fullmatch(r"[0-9a-f]{64}", ref) for ref in refs
        ) or len(set(refs)) != len(refs):
            raise ValueError("Expected at most eight distinct preapproved digest references")
        result.update(enableExpertMedia=True, sparkExpertAssetIds=refs)
    if publication_origin:
        # This repository variable is set only after connecting a trusted Preview service.
        # No runtime setting, redirect, userinfo, query, fragment or nonstandard port.
        host_label = r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
        if len(publication_origin) > 253 or not re.fullmatch(
            r"https://(?:" + host_label + r"\.)+[a-z][a-z0-9-]{1,62}",
            publication_origin,
        ):
            raise ValueError("Expected the trusted HTTPS Preview publication origin")
        result.update(
            enableExpertMedia=True,
            expertPublicationOrigin=publication_origin,
        )
    if recipe_queue not in (None, "", "false", "true"):
        raise ValueError("Expected a boolean Preview recipe queue flag")
    if recipe_queue == "true":
        if not result["enableExpertMedia"]:
            raise ValueError("Expert Community must be configured before the recipe queue")
        result["enableExpertRecipeQueue"] = True
    if native_visibility_origin:
        if native_visibility_origin != NATIVE_VISIBILITY_ORIGIN:
            raise ValueError("Expected the exact native visibility Preview origin")
        result.update(enableNativeVisibility=True, nativeVisibilityOrigin=native_visibility_origin)
    if named_cursor_profiles not in (None, "", "false", "true"):
        raise ValueError("Expected a boolean Preview named cursor profiles flag")
    if named_cursor_profiles == "true":
        result["enableNamedCursorProfiles"] = True
    if firestore_expert_visibility not in (None, "", "false", "true"):
        raise ValueError("Expected a boolean Preview Firestore Expert visibility flag")
    if firestore_expert_visibility == "true":
        result["enableFirestoreExpertVisibility"] = True
    if firestore_expert_image_paging not in (None, "", "false", "true"):
        raise ValueError("Expected a boolean Preview Firestore Expert image paging flag")
    if firestore_expert_image_paging == "true":
        if result.get("enableFirestoreExpertVisibility") is not True:
            raise ValueError("Expert image paging requires the direct Firestore Expert source")
        result["enableFirestoreExpertImagePaging"] = True
    if regular_publication not in (None, "", "required"):
        raise ValueError("Expected required mode for the combined Preview Regular publication path")
    if regular_publication == "required":
        if publication_origin != NATIVE_VISIBILITY_ORIGIN:
            raise ValueError("Combined Preview requires the exact Regular finalization origin")
        result.update(
            enableRegularPublicationReceipts=True,
            enableRegularFinalization=True,
            regularFinalizationOrigin=NATIVE_VISIBILITY_ORIGIN,
        )
    if regular_finalize not in (None, "", "false", "true"):
        raise ValueError("Expected a boolean Preview Regular finalize flag")
    if regular_finalize == "true":
        if regular_publication != "required" or publication_origin != NATIVE_VISIBILITY_ORIGIN:
            raise ValueError("Durable Regular wake requires the exact authorized combined Preview path")
        result["enableRegularDurableWakeReceipt"] = True
    if expert_creator_source_alias not in (None, "", "false", "true"):
        raise ValueError("Expected a boolean Preview Expert creator source alias flag")
    if expert_creator_source_alias == "true":
        if (publication_origin != NATIVE_VISIBILITY_ORIGIN
                or result.get("enableExpertMedia") is not True
                or result.get("enableFirestoreExpertVisibility") is not True
                or result.get("enableFirestoreExpertImagePaging") is not True):
            raise ValueError("Expert creator proof requires exact Preview origin and direct Expert catalog")
        result["enableExpertCreatorSourceAlias"] = True
    return result


def main():
    try:
        staged = make_client_config(
            os.environ.get("POINTIFY_PREVIEW_FIREBASE_CLIENT_CONFIG"),
            os.environ.get("POINTIFY_PREVIEW_SPARK_EXPERT_ASSET_IDS"),
            os.environ.get("POINTIFY_PREVIEW_EXPERT_PUBLISH_ORIGIN"),
            os.environ.get("POINTIFY_PREVIEW_EXPERT_RECIPE_QUEUE"),
            os.environ.get("POINTIFY_PREVIEW_NATIVE_VISIBILITY_ORIGIN"),
            os.environ.get("POINTIFY_PREVIEW_NAMED_CURSOR_PROFILES"),
            os.environ.get("POINTIFY_PREVIEW_FIRESTORE_EXPERT_VISIBILITY"),
            os.environ.get("POINTIFY_PREVIEW_FIRESTORE_EXPERT_IMAGE_PAGING"),
            os.environ.get("POINTIFY_PREVIEW_REGULAR_PUBLICATION"),
            os.environ.get("POINTIFY_PREVIEW_REGULAR_FINALIZE"),
            os.environ.get("POINTIFY_PREVIEW_EXPERT_CREATOR_SOURCE_ALIAS"),
        )
    except (ValueError, TypeError):
        raise SystemExit("Invalid Preview Firebase client configuration; nothing staged") from None
    target = Path(sys.argv[1])
    target.mkdir(mode=0o700, parents=True, exist_ok=False)
    (target / ASSET).write_text(json.dumps(staged, sort_keys=True) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
