"""Protected owner-only refresh of existing public library assets and moderated pages."""
from base64 import b64decode
import json
import re
from urllib.request import Request

from github_cursor_library_candidate import LibraryCandidate, MAX_FILES, _sha
from library_release_assets import API, NAME, STEM, LibraryRelease, Unavailable, _asset, _manifest
from render_creator_github_files import (LIBRARY_DIR, PAGE_BASE, render_public_cursor_library,
    render_library_detail, verified_expert_creator_link)
from reviewed_regular_metadata import (
    REVIEWED_ORIGINALS, REVIEWED_CREATOR_PATH, historical_detail_page,
    project_reviewed_creator, reviewed_current_stems,
)

LEDGER = f"{LIBRARY_DIR}/asset-index.json"
HANDLE = re.compile(r"[a-z][a-z0-9_]{2,63}")
CURSOR = re.compile(r"cursor-[a-f0-9]{64}")
MAX_GITHUB_OPS = 8
MAX_CREATOR_PAGES = 64
MAX_DOC_BYTES = 100_000


def _strict_pairs(pairs):
    data = dict(pairs)
    if len(data) != len(pairs):
        raise Unavailable()
    return data


def _row_identity(row):
    name, asset, size, digest = _asset(row)
    return name, (asset, size, digest)


def _ledger_ids(body, release_id, previously_moderated):
    if body is None:
        return {}
    try:
        data = json.loads(body, object_pairs_hook=_strict_pairs)
    except (TypeError, ValueError):
        raise Unavailable() from None
    if (type(data) is not dict or set(data) != {"schema", "release", "assets"} or type(data["schema"]) is not int
            or data["schema"] != 1 or type(data["release"]) is not int or data["release"] != release_id
            or type(data["assets"]) is not list or len(data["assets"]) > MAX_FILES * 2):
        raise Unavailable()
    found, ids = {}, set()
    for row in data["assets"]:
        if (type(row) is not dict or set(row) != {"id", "name", "size", "sha256"} or type(row["name"]) is not str
                or not NAME.fullmatch(row["name"]) or row["name"] in found
                or row["name"].split(".", 1)[0] not in previously_moderated
                or type(row["id"]) is not int or row["id"] <= 0 or row["id"] in ids
                or type(row["size"]) is not int or not 0 < row["size"] <= 2_000_000
                or type(row["sha256"]) is not str or re.fullmatch(r"[a-f0-9]{64}", row["sha256"]) is None):
            raise Unavailable()
        found[row["name"]] = row["id"], row["size"], row["sha256"]
        ids.add(row["id"])
    for name in found:
        stem, suffix = name.rsplit(".", 1)
        if stem + (".pointify" if suffix == "png" else ".png") not in found:
            raise Unavailable()
    return found


def _ledger_text(release_id, current):
    rows = [{"name": name, "id": asset, "size": size, "sha256": digest}
            for name, (asset, size, digest) in sorted(current.items())]
    return json.dumps({"schema": 1, "release": release_id, "assets": rows},
                      sort_keys=True, separators=(",", ":")) + "\n"


class ManagedPublicRelease(LibraryRelease):
    """Fixed public prerelease only. No create, replace, bulk delete, or release edit."""
    def retire_asset(self, release_id, name, expected):
        if (self.release_id() != release_id or type(name) is not str or NAME.fullmatch(name) is None
                or type(expected) is not tuple or len(expected) != 3 or type(expected[0]) is not int or expected[0] <= 0):
            raise Unavailable()
        current = self.list_assets(release_id).get(name)
        if current is None or _row_identity(current) != (name, expected):
            raise Unavailable()
        url = API + "/releases/assets/" + str(expected[0])
        request = Request(url, method="DELETE", headers={
            "Authorization": "Bearer " + self._token, "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
        })
        try:
            with self._http.open(request, timeout=12) as response:
                if response.status != 204 or response.geturl() != url or response.read(1):
                    raise Unavailable()
        except Exception:
            raise Unavailable() from None


def _is_blob(entry):
    return entry.get("mode") == "100644" and entry.get("type") == "blob"


def _is_tree(entry):
    return entry.get("mode") == "040000" and entry.get("type") == "tree"


class ManagedPublicCandidate(LibraryCandidate):
    """Normal candidate branch only; existing moderated creator links remain provenance."""
    def __init__(self, client, main, *, open_review=False):
        if open_review is not False:
            raise Unavailable()
        super().__init__(client, main, open_review=False)
        self.branch = "automation/community-cursor-library-refresh-" + self.main
        self.ref = "refs/heads/" + self.branch

    def _staging_tip(self):
        refs = self.client.call("GET", "/git/matching-refs/heads/" + self.branch)
        if type(refs) is not list or len(refs) > 1:
            raise Unavailable()
        if not refs:
            return None
        entry = refs[0]
        if (type(entry) is not dict or entry.get("ref") != self.ref
                or type(entry.get("object")) is not dict or entry["object"].get("type") != "commit"):
            raise Unavailable()
        return _sha(entry["object"].get("sha"))

    def _check_staging_review(self):
        # Refresh does not create or mutate a pull request.
        pass

    def _publish_candidate(self, tip, commit):
        if tip is None:
            row = self.client.call("POST", "/git/refs", data={"ref": self.ref, "sha": commit})
        else:
            row = self.client.call("PATCH", "/git/refs/heads/" + self.branch,
                                   data={"sha": commit, "force": False})
        if type(row) is not dict or row.get("ref") != self.ref or self._ref(self.ref) != commit:
            raise Unavailable()

    def preflight(self, files, stale):
        self.assert_current_main()
        tip = self._staging_tip()
        self._candidate_ok(tip or self.main, files, stale)

    def _managed_path(self, path):
        return super()._managed_path(path) or path == LEDGER or path in getattr(self, "_creator_paths", ())

    def _text(self, blob):
        if not _is_blob(blob):
            raise Unavailable()
        ident = _sha(blob.get("sha"))
        data = self.client.call("GET", "/git/blobs/" + ident)
        if (type(data) is not dict or data.get("sha") != ident or type(data.get("size")) is not int
                or not 1 <= data["size"] <= MAX_DOC_BYTES or data.get("encoding") != "base64"
                or type(data.get("content")) is not str or len(data["content"]) > MAX_DOC_BYTES * 2):
            raise Unavailable()
        try:
            decoded = b64decode(data["content"].replace("\n", ""), validate=True)
            text = decoded.decode("utf-8")
        except (ValueError, UnicodeError):
            raise Unavailable() from None
        if len(decoded) != data["size"] or not text.endswith("\n"):
            raise Unavailable()
        return text

    def assert_no_typed_event_index(self):
        """Legacy full refresh cannot verify typed events or safely reproject their rows."""
        self.assert_current_main()
        docs = self._subtree(self._tree_for(self.main), "docs")
        if not docs or "community-cursor-event-index.json" in self._entries(docs):
            # Any presence, including malformed or empty, reserves this generation for
            # the exact typed-event reconciliation path. Do not read or infer receipts.
            raise Unavailable()

    def _baseline(self):
        self.assert_current_main()
        docs = self._subtree(self._tree_for(self.main), "docs")
        folder = self._subtree(docs, "community-cursor-library") if docs else None
        if not folder:
            raise Unavailable()
        entries = self._entries(folder)
        if (not _is_blob(entries.get("README.md", {}))
                or entries.keys() - {"README.md", "asset-index.json", "creators", "cursors"}):
            raise Unavailable()
        for name in ("creators", "cursors"):
            if name in entries and not _is_tree(entries[name]):
                raise Unavailable()
        if "asset-index.json" in entries and not _is_blob(entries["asset-index.json"]):
            raise Unavailable()
        cursor = self._entries(entries["cursors"]["sha"]) if "cursors" in entries else {}
        if len(cursor) > MAX_FILES or any(not key.endswith(".md") or not STEM.fullmatch(key[:-3])
                                          or not _is_blob(value) for key, value in cursor.items()):
            raise Unavailable()
        creators = self._entries(entries["creators"]["sha"]) if "creators" in entries else {}
        if len(creators) > MAX_CREATOR_PAGES or any(not HANDLE.fullmatch(k) or not _is_tree(v) for k, v in creators.items()):
            raise Unavailable()
        return entries, cursor, creators

    def read_moderated_stems(self):
        _, cursor, _ = self._baseline()
        return frozenset(name[:-3] for name in cursor)

    def read_existing_index(self):
        # Reuse only the immutable Main tree entry already observed by
        # read_context, with the existing current-Main fence before access.
        self.assert_current_main()
        blob = getattr(self, "_existing_index_blob", None)
        if blob is None:
            entries, _, _ = self._baseline()
            blob = entries["README.md"]
        return self._text(blob)

    def read_context(self):
        entries, cursor, creators = self._baseline()
        self._existing_index_blob = dict(entries["README.md"])
        pages = {name[:-3]: self._text(blob) for name, blob in cursor.items()}
        actual = {}
        for handle, creator in creators.items():
            children = self._entries(creator["sha"])
            if set(children) != {"README.md"}:
                raise Unavailable()
            actual[f"{LIBRARY_DIR}/creators/{handle}/README.md"] = self._text(children["README.md"])
        self._creator_paths = frozenset(actual)
        return pages, actual, self._text(entries["asset-index.json"]) if "asset-index.json" in entries else None


def _cells(line):
    if not line.startswith("| ") or not line.endswith(" |"):
        raise Unavailable()
    return line[2:-2].split(" | ")


def _creator_projection(creator_pages, retiring):
    """Remove only known exact generated creator cards; never guess malformed edits."""
    patched, hosts = {}, {}
    for path, original in creator_pages.items():
        handle = path.split("/")[-2]
        lines = original.splitlines()
        result = []
        index = 0
        while index < len(lines):
            line = lines[index]
            if not line.startswith("| "):
                if set(CURSOR.findall(line)) & retiring:
                    raise Unavailable()
                result.append(line)
                index += 1
                continue
            block = [_cells(row) for row in lines[index:index + 5]]
            if len(block) != 5 or not block[0] or any(len(row) != len(block[0]) for row in block):
                raise Unavailable()
            keep = []
            for column, cell in enumerate(block[0]):
                found = CURSOR.findall(cell)
                if not found:
                    if any(CURSOR.search(row[column]) for row in block):
                        raise Unavailable()
                    continue
                if (len(found) != 1 or f"../../cursors/{found[0]}.md" not in cell
                        or block[3][column] != "`" + handle + "`"
                        or any(set(CURSOR.findall(row[column])) - {found[0]} for row in block)):
                    raise Unavailable()
                stem = found[0]
                if stem in hosts and hosts[stem] != handle:
                    raise Unavailable()
                hosts[stem] = handle
                if stem not in retiring:
                    keep.append(column)
            if keep:
                result.extend("| " + " | ".join(row[column] for column in keep) + " |" for row in block)
            else:
                result.append("No cursors listed in this category yet.")
            index += 5
        # An unchanged page stays byte-for-byte unchanged (including trailing lines).
        if set(CURSOR.findall(original)) & retiring:
            revised = "\n".join(result).rstrip() + "\n"
            if set(CURSOR.findall(revised)) & retiring:
                raise Unavailable()
            patched[path] = revised
    return patched, hosts


def _decorate_index(text, hosts):
    lines = text.splitlines()
    for i in range(len(lines) - 3):
        if not lines[i].startswith("| **["):
            continue
        titles = _cells(lines[i])
        owners = _cells(lines[i + 3])
        if len(titles) != len(owners):
            raise Unavailable()
        for j, cell in enumerate(titles):
            matched = CURSOR.findall(cell)
            if len(matched) == 1 and matched[0] in hosts:
                handle = hosts[matched[0]]
                owners[j] = f"[`{handle}`](creators/{handle}/)"
        lines[i + 3] = "| " + " | ".join(owners) + " |"
    return "\n".join(lines) + "\n"


def _expert_index_sections(index):
    if type(index) is not str:
        raise Unavailable()
    return re.findall(r"^## Expert\n(.*?)(?=^## |\Z)", index, flags=re.MULTILINE | re.DOTALL)


def _assert_no_prior_v2_attribution(pages, index, expert):
    # The v1 catalog cannot prove real Expert attribution or its freshness.
    # A previously verified external creator link therefore reserves this state
    # for v2; a v1 refresh must not erase it, preserve it as fresh, or retire it.
    current = {entry["row"]["stem"] for entry in expert["rows"]}
    if (any(PAGE_BASE in body and (stem in current or "\n\nType: Expert\n\n" in body)
                for stem, body in pages.items())
            or any(PAGE_BASE in section for section in _expert_index_sections(index))):
        raise Unavailable()


def _assert_exact_existing_expert_scope(pages, index, owners):
    # Attribution-only adoption changes neither eligibility nor visibility. It
    # cannot leave stale public Expert cards behind or recreate missing ones.
    # Any difference needs a separately reviewed publish/retire path.
    existing = set()
    for stem, body in pages.items():
        if type(stem) is not str or not STEM.fullmatch(stem) or type(body) is not str:
            raise Unavailable()
        parts = body.split("\n\n", 2)
        if len(parts) != 3 or not parts[0].startswith("# ") or parts[1] not in ("Type: Regular", "Type: Expert"):
            raise Unavailable()
        if parts[1] == "Type: Expert":
            existing.add(stem)
    sections = _expert_index_sections(index)
    if len(sections) != 1 or set(CURSOR.findall(sections[0])) != existing or existing != set(owners):
        raise Unavailable()


def _repair_expert_detail(row, current, digests, proof):
    generic = render_library_detail(row, "Expert", digests, {})
    desired = render_library_detail(row, "Expert", digests, {}, verified_expert=proof)
    if current == desired:
        return desired, None
    parts = current.split("\n\n")
    previous = generic.split("\n\n")
    if len(parts) != len(previous) or parts[:2] != previous[:2] or parts[3:] != previous[3:]:
        raise Unavailable()
    if parts[2] == previous[2]:
        return desired, None
    legacy = re.fullmatch(r"\[`([a-z][a-z0-9_]{2,63})`\]\(\.\./creators/\1/\)", parts[2])
    if legacy is None:
        raise Unavailable()
    return desired, legacy.group(1)


def _repair_expert_index(index, owners, old_hosts):
    # Preserve all text and every Regular cell. Only exact recognized Expert
    # owner cells for the verified stems may be replaced; no new cards.
    lines = index.splitlines(keepends=True)
    section, seen = None, set()
    for pos, line in enumerate(lines):
        if line.startswith("## "):
            section = line.rstrip("\n")
        if not line.startswith("| **["):
            continue
        if pos + 4 >= len(lines):
            raise Unavailable()
        rows = [_cells(value.rstrip("\n")) for value in lines[pos:pos+5]]
        if any(len(row) != len(rows[0]) for row in rows):
            raise Unavailable()
        altered = False
        for col, title in enumerate(rows[0]):
            matches = CURSOR.findall(title)
            if len(matches) != 1 or matches[0] not in owners:
                continue
            stem = matches[0]
            if section != "## Expert" or stem in seen or not re.fullmatch(r"\*\*\[[^\]\n]+\]\(cursors/"+stem+r"\.md\)\*\*", title):
                raise Unavailable()
            if any(CURSOR.findall(rows[i][col]) != [stem] * (2 if i == 2 else 1) for i in (2, 4)):
                raise Unavailable()
            prior = old_hosts.get(stem)
            expected = ("Sample cursor" if prior is None else f"[`{prior}`](creators/{prior}/)")
            desired = verified_expert_creator_link(owners[stem])
            if rows[3][col] not in (expected, desired):
                raise Unavailable()
            if rows[3][col] != desired:
                rows[3][col], altered = desired, True
            seen.add(stem)
        if altered:
            lines[pos+3] = "| " + " | ".join(rows[3]) + " |\n"
    if seen != set(owners):
        raise Unavailable()
    return "".join(lines)


def _refresh_verified_existing_expert(bundle, proof, commitment, *, assert_fresh, candidate, release):
    """Existing owner-only candidate lane; absolutely no asset uploads or retirements."""
    from expert_library_attribution_contract import expert_proof_commitment
    _, expected, payloads = _manifest(lambda: bundle)
    if expert_proof_commitment(bundle[1], proof) != commitment:
        raise Unavailable()
    owners = {row["stem"]: row for row in proof}
    if not owners:
        raise Unavailable()
    candidate.assert_no_typed_event_index()
    pages, creators, prior_ledger = candidate.read_context()
    if not set(owners) <= set(pages):
        raise Unavailable()  # This lane repairs existing exact public rows only.
    if candidate._staging_tip() not in (None, candidate.main):
        raise Unavailable()  # Never overwrite another pending candidate.
    index = candidate.read_existing_index()
    _assert_exact_existing_expert_scope(pages, index, owners)
    release_id = release.release_id()
    prior = _ledger_ids(prior_ledger, release_id, frozenset(pages))

    def observed():
        candidate.assert_current_main()
        if release.release_id() != release_id:
            raise Unavailable()
        rows = release.list_assets(release_id)
        current = dict(_row_identity(row) for row in rows.values())
        if current.keys() != rows.keys() or len({row[0] for row in current.values()}) != len(current):
            raise Unavailable()
        return current

    inventory = observed()
    if any(inventory.get(name) != identity for name, identity in prior.items()):
        raise Unavailable()
    ledger = dict(prior)
    for stem in owners:
        for suffix in (".png", ".pointify"):
            name = stem + suffix
            row = inventory.get(name)
            if row is None or name not in expected or row[1:] != (len(payloads[name]), expected[name]):
                raise Unavailable()  # No upload, repair or substitution here.
            ledger[name] = row
    if len({row[0] for row in ledger.values()}) != len(ledger):
        raise Unavailable()
    updated, previous_hosts = {}, {}
    for entry in bundle[1]["rows"]:
        row, stem = entry["row"], entry["row"]["stem"]
        revised, host = _repair_expert_detail(row, pages[stem], expected, owners[stem])
        updated[stem], previous_hosts[stem] = revised, host
    creator_updates, hosts = _creator_projection(creators, set(owners))
    if any(hosts.get(stem) != previous_hosts[stem] for stem in owners):
        raise Unavailable()  # Old display provenance must be exact, never authority.
    new_index = _repair_expert_index(index, owners, previous_hosts)
    files = {f"{LIBRARY_DIR}/cursors/{stem}.md": updated.get(stem, body) for stem, body in pages.items()}
    files.update(creators)
    files.update(creator_updates)
    files[f"{LIBRARY_DIR}/README.md"] = new_index
    files[LEDGER] = _ledger_text(release_id, ledger)
    if len(files) > MAX_FILES:
        raise Unavailable()
    candidate.preflight(set(files), ())

    def before_update():
        if observed() != inventory or candidate._staging_tip() not in (None, candidate.main):
            raise Unavailable()
        assert_fresh()

    before_update()
    return candidate.stage(files, (), (), before_update=before_update), 2 * len(owners)


def refresh_existing_public_library(bundle, *, assert_fresh, candidate, release, note=lambda _: None,
                                    expert_attribution=None):
    """Execute exact scoped asset operations before staging the normal docs candidate."""
    note("github-refresh-bundle")
    if expert_attribution is not None:
        if type(expert_attribution) is not tuple or len(expert_attribution) != 2 or not callable(assert_fresh):
            raise Unavailable()
        return _refresh_verified_existing_expert(bundle, *expert_attribution, assert_fresh=assert_fresh,
                                                 candidate=candidate, release=release)
    if type(bundle) is not tuple or len(bundle) != 3 or not callable(assert_fresh):
        raise Unavailable()
    _, expected, payloads = _manifest(lambda: bundle)
    current_stems = frozenset(name.split(".", 1)[0] for name in expected)
    note("github-refresh-typed-event-index")
    candidate.assert_no_typed_event_index()
    note("github-refresh-baseline")
    pages, creators, prior_ledger = candidate.read_context()
    _assert_no_prior_v2_attribution(pages, candidate.read_existing_index(), bundle[1])
    prior = frozenset(pages)
    if any(type(stem) is not str or not STEM.fullmatch(stem) for stem in prior):
        raise Unavailable()
    release_id = release.release_id()

    def observed():
        candidate.assert_current_main()
        if release.release_id() != release_id:
            raise Unavailable()
        rows = release.list_assets(release_id)
        current = dict(_row_identity(row) for row in rows.values())
        if (current.keys() != rows.keys() or len({x[0] for x in current.values()}) != len(current)
                or len(current) > MAX_FILES * 2):
            raise Unavailable()
        return current

    note("github-refresh-release-inventory")
    prior_assets = _ledger_ids(prior_ledger, release_id, prior)
    inventory = observed()
    for name, details in inventory.items():
        if name in prior_assets and prior_assets[name] != details:
            raise Unavailable()
        if name in expected and details[1:] != (len(payloads[name]), expected[name]):
            raise Unavailable()
    stale = prior - current_stems
    retirement = {name: details for name, details in inventory.items() if name.split(".", 1)[0] in stale}
    note("github-refresh-stale-unledgered")
    if any(prior_assets.get(name) != details for name, details in retirement.items()):
        raise Unavailable()  # no historical ledger, no authorized asset deletion
    note("github-refresh-eligibility")
    missing = sorted(expected.keys() - inventory.keys())
    if len(missing) + len(retirement) > MAX_GITHUB_OPS:
        raise Unavailable()

    regular, expert, _ = bundle
    from recover_exact_legacy_two_workflow import recovered_metadata_for_full_refresh
    recovered = recovered_metadata_for_full_refresh(regular, expected, payloads, pages, creators, prior_assets)
    files, retire_pages, retiring = render_public_cursor_library(
        regular=regular, expert=expert, public_assets=expected, previous_stems=prior,
        recovered_metadata=recovered,
    )
    if frozenset(retiring) != stale:
        raise Unavailable()
    # Exact reserved historical rows only; complete source already validated by _manifest.
    try:
        reviewed_active = reviewed_current_stems(regular, expected)
        original_creator = creators.get(REVIEWED_CREATOR_PATH)
        revised_creator = project_reviewed_creator(original_creator, reviewed_active)
    except ValueError:
        raise Unavailable() from None
    projected_creators = dict(creators)
    if revised_creator is not None:
        projected_creators[REVIEWED_CREATOR_PATH] = revised_creator
    creator_updates, hosts = _creator_projection(projected_creators, stale)
    if revised_creator != original_creator:
        creator_updates.setdefault(REVIEWED_CREATOR_PATH, revised_creator)
    files.update(creator_updates)
    main_doc = f"{LIBRARY_DIR}/README.md"
    files[main_doc] = _decorate_index(files[main_doc], hosts)
    for stem in current_stems & prior:
        page = pages[stem]
        if set(CURSOR.findall(page)) & stale:
            raise Unavailable()
        if stem in REVIEWED_ORIGINALS and stem not in reviewed_active:
            if page == historical_detail_page(stem):
                continue  # Keep the freshly generated generic detail, not stale historical attribution.
            if (page.startswith("# " + REVIEWED_ORIGINALS[stem][2] + "\n")
                    or "../creators/pixel_otter_0260/" in page):
                raise Unavailable()  # Ambiguous edits need review, never silently overwrite.
        files[f"{LIBRARY_DIR}/cursors/{stem}.md"] = page
    if len(files) + len(retire_pages) + 1 > MAX_FILES:
        raise Unavailable()

    note("github-refresh-candidate-preflight")
    candidate.preflight(set(files) | {LEDGER}, retire_pages)
    note("github-refresh-public-assets")
    if missing or retirement:
        assert_fresh()
        if observed() != inventory:
            raise Unavailable()
    for name in missing:
        candidate.assert_current_main()
        if release.release_id() != release_id:
            raise Unavailable()
        name2, identity = _row_identity(release.upload_asset(release_id, name, payloads[name]))
        if name2 != name or identity[1:] != (len(payloads[name]), expected[name]) or identity[0] in {
                row[0] for row in inventory.values()}:
            raise Unavailable()
        inventory[name] = identity

    if missing and retirement:
        assert_fresh()
        if observed() != inventory:
            raise Unavailable()
    for name, identity in sorted(retirement.items()):
        candidate.assert_current_main()
        release.retire_asset(release_id, name, identity)
        del inventory[name]

    final = observed()
    if final != inventory or not expected.keys() <= final.keys():
        raise Unavailable()
    files[LEDGER] = _ledger_text(release_id, {name: final[name] for name in expected})

    def immediately_before_pages():
        if observed() != final:
            raise Unavailable()
        assert_fresh()

    note("github-refresh-candidate-stage")
    return candidate.stage(files, retire_pages, retiring, before_update=immediately_before_pages), len(expected)
