"""Explicit owner-only exact two-row recovery, source-review draft.

Only the existing protected cloud writer workflow may call run_from_workflow.
No dispatch, generic target, full-manifest fallback, reupload/adoption of other
assets, retirement, or main mutation. A partial upload failure stops for review;
no automatic cleanup or resume. Both exact source receipts and GitHub state must
preflight before the first create-only upload. The only policy exception is the
exact enrolled ce98 historical tuple, after reviewed candidate docs/ledger.
"""
from base64 import b64decode, b64encode
from copy import deepcopy
from hashlib import sha256
import json
import re
from time import monotonic
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, Request, build_opener

from library_release_assets import LIMIT, LibraryRelease, Unavailable
from plan_exact_regular_adoption import OLD_ALIAS, OLD_IDS, OLD_PNG, OLD_PROFILE, OLD_ID, OLD_STEM, OLD_RELEASE, _baseline, _placeholder
from plan_exact_legacy_candidate import (MISSING_ID, MISSING_STEM, MISSING_PNG, MISSING_PROFILE,
    CREATOR, CREATOR_PAGE, INDEX, LEDGER, LIBRARY, ORIGIN, _receipt, _canonical, _target,
    _render_files, _append_regular, _card, generated_regular_title)
from prepare_regular_gallery_workflow import _mint_job_token
from publish_github_gallery import GitHub
from read_public_cursor_library import ORIGIN as RENDER_ORIGIN
from refresh_managed_public_cursor_library import ManagedPublicCandidate, _ledger_ids, _row_identity
from regular_render_gallery_preflight import _NoRedirect, _TOKEN, _pairs
from render_creator_github_files import LIBRARY_UNLISTED_STEMS
from review_missing_public_pairs import _inventory, ReconciliationUnavailable
from selected_regular_library_client import SelectedUnavailable
from verify_public_cursor_library_workflow import _SOCKET_SECONDS

RECOVERY_ROUTE = RENDER_ORIGIN + "/api/expert/v2/gallery/library-creator-regular-recovery-asset"
RECOVERY_LIMIT = 2 * (((LIMIT + 2) // 3) * 4) + 32768
REVIEWED_REVISION = "d075000cded28969a2b38e8c2408dffc4b8115bb62c3b9a8e54451235eee5235"
TARGETS = ((OLD_STEM, OLD_PNG, OLD_PROFILE, OLD_ID), (MISSING_STEM, MISSING_PNG, MISSING_PROFILE, MISSING_ID))
EXACT_SELECTION = {stem:(png,profile,ident) for stem,png,profile,ident in TARGETS}
# Separate explicit user-reviewed intent, not implied by the operation name.
LIFT_INTENT = OLD_ID + ":" + OLD_STEM + ":" + OLD_PNG + ":" + OLD_PROFILE


def need(ok):
    if not ok:
        raise Unavailable()


def reviewed_mode(env, commit, selected):
    need(env.get("POINTIFY_LIBRARY_OPERATION") == "recover-legacy-reviewed-two"
         and env.get("GITHUB_SHA") == env.get("GITHUB_WORKFLOW_SHA") == commit
         and env.get("GITHUB_RUN_ATTEMPT") == "1"
         and env.get("POINTIFY_LIBRARY_REVIEWED_SHA") == commit
         and env.get("POINTIFY_LIBRARY_REVIEWED_CREATOR") == OLD_ALIAS
         and env.get("POINTIFY_LIBRARY_REVIEWED_REVISION") == REVIEWED_REVISION
         and env.get("POINTIFY_LIBRARY_REVIEWED_LEGACY_LIFT") == LIFT_INTENT
         and selected == (OLD_ALIAS, EXACT_SELECTION) and not env.get("POINTIFY_LIBRARY_WAKE"))


def _post_recovery(token, body, *, deadline):
    def fail(label):
        raise SelectedUnavailable("render-selected-" + label)

    if type(token) is not str or not 1 <= len(token) <= 8192 or _TOKEN.fullmatch(token) is None:
        fail("token")
    remaining = deadline - monotonic()
    if remaining <= 0:
        fail("deadline")
    request = Request(RECOVERY_ROUTE, method="POST", data=body, headers={
        "Authorization": "Bearer " + token, "Accept": "application/json",
        "Content-Type": "application/json", "Cache-Control": "no-store",
    })
    try:
        with build_opener(ProxyHandler({}), _NoRedirect()).open(request, timeout=min(remaining, _SOCKET_SECONDS)) as reply:
            if reply.status != 200:
                fail("http")
            if reply.geturl() != RECOVERY_ROUTE:
                fail("url")
            if reply.headers.get_content_type() != "application/json":
                fail("content-type")
            if reply.headers.get_all("Content-Encoding"):
                fail("content-encoding")
            lengths = reply.headers.get_all("Content-Length", [])
            encodings = reply.headers.get_all("Transfer-Encoding", [])
            if (len(lengths) > 1 or (lengths and encodings)
                    or (encodings and (len(encodings) != 1 or encodings[0].strip().lower() != "chunked"))):
                fail("content-length")
            if lengths:
                text = lengths[0]
                if not text.isascii() or not text.isdecimal() or len(text) > 8 or not 1 <= int(text) <= RECOVERY_LIMIT:
                    fail("content-length")
                advertised = int(text)
            else:
                advertised = None
            result = bytearray()
            while len(result) <= RECOVERY_LIMIT:
                if monotonic() >= deadline:
                    fail("deadline")
                chunk = reply.read1(min(65_536, RECOVERY_LIMIT + 1 - len(result)))
                if monotonic() >= deadline:
                    fail("deadline")
                if type(chunk) is not bytes or len(chunk) > 65_536:
                    fail("body")
                if not chunk:
                    if not result or (advertised is not None and len(result) != advertised):
                        fail("short-body")
                    return bytes(result)
                result.extend(chunk)
                if advertised is not None and len(result) > advertised:
                    fail("trailing-body")
            fail("content-length")
    except HTTPError:
        fail("http")
    except TimeoutError:
        fail("timeout")
    except URLError as error:
        fail("timeout" if isinstance(error.reason, TimeoutError) else "transport")
    except OSError:
        fail("transport")



def decode_recovery(raw, target):
    need(type(raw) is bytes and 0 < len(raw) <= RECOVERY_LIMIT)
    data = json.loads(raw.decode("ascii"), object_pairs_hook=_pairs)
    need(type(data) is dict and set(data) == {"schema","kind","creatorAlias","revision","rows"}
         and type(data["schema"]) is int and data["schema"] == 1
         and data["kind"] == "creator-regular-exact-recovery-asset"
         and data["creatorAlias"] == OLD_ALIAS and data["revision"] == REVIEWED_REVISION
         and type(data["rows"]) is list and len(data["rows"]) == 1)
    need(type(data["rows"][0]) is dict)
    row = dict(data["rows"][0])
    need(set(row) == set(target) | {"creatorAlias","revision","status","pngSize","profileSize",
         "creatorName","creatorCommitment","pngBase64","profileBase64"}
         and all(row[key] == value for key,value in target.items())
         and row["status"] == "verified" and row["revision"] == REVIEWED_REVISION
         and row["creatorAlias"] == OLD_ALIAS)
    payloads = {}
    for label in ("png","profile"):
        encoded = row.pop(label+"Base64")
        need(type(encoded) is str and 0 < len(encoded) <= ((LIMIT+2)//3)*4)
        body = b64decode(encoded, validate=True)
        need(b64encode(body).decode("ascii") == encoded and type(row[label+"Size"]) is int
             and 0 < len(body) == row[label+"Size"] <= LIMIT and sha256(body).hexdigest() == row[label+"Sha256"])
        payloads[label] = body
    expected = {k:v for k,v in row.items() if k not in ("creatorName","creatorCommitment")}
    observation = {"row":row, **payloads}
    _receipt(observation,expected)
    # Strict safe finite system title, never source/local text.
    generated_regular_title(payloads["profile"],expected["profileSha256"])
    return expected, observation


class ExactLegacyCandidate(ManagedPublicCandidate):
    def __init__(self, client, main):
        super().__init__(client,main,open_review=False)
        self.branch = "automation/community-exact-legacy-two-" + main
        self.ref = "refs/heads/" + self.branch

    def complete_docs(self):
        pages, creators, ledger = self.read_context()  # validates exact managed tree and rejects typed index
        entries, _, _ = self._baseline()
        root = self._entries(self._tree_for(self.main))
        docs = {"README.md":self._text(root["README.md"]), INDEX:self._text(entries["README.md"]),
                **creators, **{f"{LIBRARY}/cursors/{stem}.md":page for stem,page in pages.items()}}
        return docs, ledger


def _rows(assets):
    return [dict(name=name,id=ident,size=size,sha256=digest) for name,(ident,size,digest) in sorted(assets.items())]


def _assert_no_typed_index(candidate):
    candidate.assert_current_main()
    docs_tree=candidate._subtree(candidate._tree_for(candidate.main),"docs")
    need(docs_tree is not None)
    entries=candidate._entries(docs_tree)  # exact SHA, untruncated validated tree
    need(type(entries) is dict and "community-cursor-event-index.json" not in entries)
    candidate.assert_current_main()
    return True


def snapshot(candidate, release):
    candidate.assert_current_main()
    typed_absent=_assert_no_typed_index(candidate)
    need(release.release_id() == OLD_RELEASE)
    docs, ledger_text = candidate.complete_docs()
    details = {path.rsplit("/",1)[-1][:-3] for path in docs if path.startswith(LIBRARY+"/cursors/")}
    browsed = set(re.findall(r"\]\(cursors/(cursor-[a-f0-9]{64})\.md\)",docs[INDEX]))
    need(browsed <= details)
    assets = dict(_row_identity(row) for row in release.list_assets(OLD_RELEASE).values())
    ledger = _ledger_ids(ledger_text,OLD_RELEASE,details)
    need(all(assets.get(name) == identity for name,identity in ledger.items()))
    exact = [s for s in details if all(ORIGIN+s+suffix in docs[f"{LIBRARY}/cursors/{s}.md"] for suffix in (".png",".pointify"))]
    value = dict(inventory=dict(complete=True,main=candidate.main,releaseTag="community-cursor-library",releaseId=OLD_RELEASE,
              assets=_rows(assets),ledger=_rows(ledger),browsed=sorted(browsed),details=sorted(details),detailPairs=sorted(exact)),
              documents=docs,completeManagedDocuments=True,unlisted=LIBRARY_UNLISTED_STEMS,typedIndexAbsent=typed_absent)
    _inventory(value["inventory"])
    candidate.assert_current_main()
    return value


def _public_bytes(release, asset_id, name, expected):
    """Independent *unauthenticated* download by the exact public asset URL.

    The immutable listed ID and complete release are verified before and after
    reading. No bearer goes to GitHub's release CDN, no arbitrary URL or proxy.
    """
    need(release.release_id() == OLD_RELEASE)
    entry = release.list_assets(OLD_RELEASE).get(name)
    need(entry is not None and _row_identity(entry) == (name,expected) and expected[0] == asset_id)
    opener = build_opener(ProxyHandler({}),_NoRedirect())
    url = ORIGIN+name
    try:
        reply = opener.open(Request(url,headers={"Accept":"application/octet-stream"}),timeout=12)
    except HTTPError as err:
        need(err.code in (302,303,307,308) and err.geturl() == url)
        loc = err.headers.get("Location",""); err.close()
        parsed = urlsplit(loc)
        need(type(loc) is str and loc.isascii() and 1 <= len(loc) <= 8192 and parsed.scheme == "https"
             and parsed.netloc in ("release-assets.githubusercontent.com","objects.githubusercontent.com")
             and parsed.path.startswith("/") and not parsed.fragment)
        url = loc
        reply = opener.open(Request(url,headers={"Accept":"application/octet-stream"}),timeout=12)
    with reply:
        need(reply.status == 200 and reply.geturl() == url and not reply.headers.get_all("Content-Encoding"))
        chunks=[]; size=0; deadline=monotonic()+15
        while True:
            need(monotonic()<deadline)
            part=reply.read(min(65536,expected[1]+1-size))
            need(type(part) is bytes)
            if not part: break
            chunks.append(part); size+=len(part)
            need(size<=expected[1])
        body=b"".join(chunks)
    need(len(body)==expected[1] and sha256(body).hexdigest()==expected[2]
         and release.release_id()==OLD_RELEASE
         and _row_identity(release.list_assets(OLD_RELEASE)[name])==(name,expected))
    return body


def _pair_identity(expected, ids):
    return {expected["stem"]+suffix:(i,expected[label+"Size"],expected[label+"Sha256"])
            for label,suffix,i in zip(("png","profile"),(".png",".pointify"),ids,strict=True)}


def _preflight(before, old, missing):
    _baseline(before,before["inventory"]["main"],OLD_RELEASE,old,OLD_IDS,lift=True)
    assets, ledger, browsed, details, _ = _inventory(before["inventory"])
    stem=missing["stem"]
    need(stem==MISSING_STEM and stem not in browsed | details | before["unlisted"]
         and all(stem+s not in assets and stem+s not in ledger for s in (".png",".pointify"))
         and all(stem not in v for v in before["documents"].values())
         and CREATOR_PAGE in before["documents"] and before["documents"][CREATOR_PAGE].startswith("# "+CREATOR+"\n"))
    return before


def _upload_missing(release, candidate, before, missing, source, observe):
    """Only the known missing-both pair; a return/exception never attempts resume."""
    need(missing["stem"]==MISSING_STEM)
    rows = deepcopy(before["inventory"]["assets"])
    ids=[]
    for label,suffix in (("png",".png"),("profile",".pointify")):
        name=MISSING_STEM+suffix
        current=observe()
        need(current["inventory"]["assets"]==sorted(rows,key=lambda r:r["name"])
             and {k:v for k,v in current.items() if k!="inventory"}=={k:v for k,v in before.items() if k!="inventory"}
             and {k:v for k,v in current["inventory"].items() if k!="assets"}=={k:v for k,v in before["inventory"].items() if k!="assets"}
             and all(r["name"]!=name for r in rows))
        candidate.assert_current_main(); need(release.release_id()==OLD_RELEASE and candidate._staging_tip() is None)
        payload=source[label]
        need(len(payload)==missing[label+"Size"] and sha256(payload).hexdigest()==missing[label+"Sha256"])
        name2, identity=_row_identity(release.upload_asset(OLD_RELEASE,name,payload))
        ident,size,digest=identity
        need(name2==name and (size,digest)==(len(payload),sha256(payload).hexdigest()) and ident not in {r["id"] for r in rows})
        rows.append(dict(name=name,id=ident,size=size,sha256=digest)); ids.append(ident)
    return tuple(ids),sorted(rows,key=lambda r:r["name"])


def _pair_documents(after, old, missing, old_source, missing_source, new_ids):
    working=deepcopy(after)
    files=_render_files(old,old_source,working,OLD_IDS)
    for k,v in files.items():
        if k!=LEDGER: working["documents"][k]=v
    working["inventory"]["ledger"]=json.loads(files[LEDGER])["assets"]
    files.update(_render_files(missing,missing_source,working,new_ids))
    target_paths={INDEX,CREATOR_PAGE,LEDGER,f"{LIBRARY}/cursors/{OLD_STEM}.md",f"{LIBRARY}/cursors/{MISSING_STEM}.md"}
    need(set(files)==target_paths)
    need(files[f"{LIBRARY}/cursors/{OLD_STEM}.md"].count(ORIGIN+OLD_STEM+".png")==3
         and files[f"{LIBRARY}/cursors/{OLD_STEM}.md"].count(ORIGIN+OLD_STEM+".pointify")==1)
    complete={k:v for k,v in after["documents"].items() if k.startswith(LIBRARY+"/cursors/")}
    complete.update(files)
    return files,complete


def run_from_workflow(env, *, commit, selected, writer_identity, audience, token, note=lambda _:None):
    need(all(env.get(k)==v for k,v in writer_identity.items()))
    reviewed_mode(env,commit,selected)
    deadline=monotonic()+420
    candidate=ExactLegacyCandidate(GitHub(token,commit),commit)
    release=LibraryRelease(token)  # deliberately no retire_asset method
    def proofs():
        need(monotonic()<deadline)
        oidc=_mint_job_token(env,audience)  # same protected claims; bounded fresh short-lived token
        result=[]
        for stem,png,profile,ident in TARGETS:
            need(monotonic()<deadline)
            target=dict(type="legacy-regular",publicId=ident,stem=stem,pngSha256=png,profileSha256=profile)
            request=dict(schema=1,creatorAlias=OLD_ALIAS,expectedRevision=REVIEWED_REVISION,target=target)
            result.append(decode_recovery(_post_recovery(oidc,_canonical(request),deadline=deadline),target))
        return tuple(result)
    note("github-legacy-recovery-preflight")
    observed=proofs(); (old,old_source),(missing,missing_source)=observed
    before=snapshot(candidate,release); _preflight(before,old,missing)
    # Validate both actual titles and insertion shape before any upload.
    for expected,source in observed:
        title=generated_regular_title(source["profile"],expected["profileSha256"])
        for path in (INDEX,CREATOR_PAGE): _append_regular(before["documents"][path],_card(expected["stem"],title,creator_page=path==CREATOR_PAGE))
    for name,identity in _pair_identity(old,OLD_IDS).items():
        label="png" if name.endswith(".png") else "profile"
        need(_public_bytes(release,identity[0],name,identity)==old_source[label])
    paths={path for path in before["documents"] if path.startswith(LIBRARY+"/cursors/")} | {INDEX,CREATOR_PAGE,LEDGER,f"{LIBRARY}/cursors/{MISSING_STEM}.md"}
    need(candidate._staging_tip() is None)
    candidate.preflight(paths,())
    need(proofs()==observed and snapshot(candidate,release)==before)
    note("github-legacy-recovery-create-only")
    new_ids,expected_inventory=_upload_missing(release,candidate,before,missing,missing_source,lambda:snapshot(candidate,release))
    after=snapshot(candidate,release)
    expected_after=deepcopy(before); expected_after["inventory"]["assets"]=expected_inventory
    need(after==expected_after and proofs()==observed)
    for expected,source,ids in ((old,old_source,OLD_IDS),(missing,missing_source,new_ids)):
        for name,identity in _pair_identity(expected,ids).items():
            label="png" if name.endswith(".png") else "profile"
            need(_public_bytes(release,identity[0],name,identity)==source[label])
    files, complete=_pair_documents(after,old,missing,old_source,missing_source,new_ids)
    def before_update():
        need(snapshot(candidate,release)==after and proofs()==observed and candidate._staging_tip() is None)
    note("github-legacy-recovery-stage")
    staged=candidate.stage(complete,(),(),before_update=before_update)
    need(type(staged) is str and re.fullmatch(r"[a-f0-9]{40}",staged) is not None)
    # The normal PR reviewer receives only five exact changed docs. No source
    # or policy file is written by this workflow; durable lift is conditioned
    # on the reviewed exact detail, creator card, current catalog and ledger.
    comparison=candidate.client.call("GET",f"/compare/{commit}...{staged}")
    need(comparison.get("status")=="ahead" and comparison.get("merge_base_commit",{}).get("sha")==commit
         and comparison.get("behind_by")==0 and type(comparison.get("files")) is list
         and len(comparison["files"])==len(files) and {f.get("filename") for f in comparison["files"]}==set(files)
         and all(f.get("status")==("added" if f.get("filename")==f"{LIBRARY}/cursors/{MISSING_STEM}.md" else "modified")
                 for f in comparison["files"]))
    root=candidate._tree_for(staged)
    for path,body in files.items():
        pieces=path.split("/"); parent=root
        for component in pieces[:-1]:
            parent=candidate._subtree(parent,component)
            need(parent is not None)
        need(candidate._text(candidate._entries(parent)[pieces[-1]])==body)
    return "legacy-two",staged,2



def recovered_metadata_for_full_refresh(regular, expected, payloads, pages, creators, prior_assets):
    """Durable exact historic lift only after *reviewed* candidate reaches main.

    Complete authoritative current source must be separately validated. Exact
    old public creator card, detail and prior moderated ledger corroborate the
    narrow one-time owner-reviewed recovery (both exact digests, public IDs and
    existing release identity in the original candidate). New/mismatched groups
    cannot gain the exception. If the exact historic record disappears, normal
    creator retirement handles it; changed digest must await scoped review.
    """
    need(regular.get("complete") is True and type(regular.get("rows")) is list)
    current={entry["row"]["stem"] for entry in regular["rows"]}
    creator=creators.get(CREATOR_PAGE,"")
    authorized={}
    for stem,png,profile,_ in TARGETS:
        old=pages.get(stem,"")
        # No prior candidate publication = no historic exception (including
        # preexisting ce98 placeholder, even if release assets already exist).
        linked=(f"../creators/{CREATOR}/" in old or stem in creator)
        if not linked or stem not in current:
            continue
        names=(stem+".png",stem+".pointify")
        need(tuple(expected.get(n) for n in names)==(png,profile)
             and all(n in prior_assets and prior_assets[n][2]==expected[n] for n in names)
             and (stem!=OLD_STEM or tuple(prior_assets[n][0] for n in names)==OLD_IDS))
        title=generated_regular_title(payloads[names[1]],profile)
        image=ORIGIN+names[0]; profile_url=ORIGIN+names[1]
        detail="\n\n".join((f"# {title}","Type: Regular",f"[{chr(96)}{CREATOR}{chr(96)}](../creators/{CREATOR}/)",
            f'<a href="{image}"><img src="{image}" alt="{title} cursor" width="260"></a>',
            f"[**Download image**]({image}) · [**Download cursor profile**]({profile_url})",
            "[Back to the cursor library](../README.md)"))+"\n"
        # One exact generated card and matching detail; no inference from alias.
        card=_card(stem,title,creator_page=True)
        compact=card.replace(" |   |   |"," |").replace("| :---: | :---: | :---: |","| :---: |")
        need(old==detail and creator.startswith("# "+CREATOR+"\n")
             and creator.count(card)+creator.count(compact)==1)
        authorized[stem]=(title,CREATOR)
    return authorized


if __name__ == "__main__":
    import unittest
    from unittest.mock import Mock
    class Tests(unittest.TestCase):
        def setup_row(self,stem,png,profile,ident):
            return dict(type="legacy-regular",creatorAlias=OLD_ALIAS,publicId=ident,revision=REVIEWED_REVISION,
                status="verified",stem=stem,pngSha256=png,profileSha256=profile,pngSize=7,profileSize=8)
        def setUp(self):
            self.old=self.setup_row(*TARGETS[0]); self.missing=self.setup_row(*TARGETS[1])
            self.before=dict(inventory=dict(complete=True,main="a"*40,releaseTag="community-cursor-library",releaseId=OLD_RELEASE,
                assets=[dict(name=OLD_STEM+s,id=i,sha256=d,size=z) for s,i,d,z in ((".png",OLD_IDS[0],OLD_PNG,7),
                     (".pointify",OLD_IDS[1],OLD_PROFILE,8))],ledger=[],browsed=[],details=[OLD_STEM],detailPairs=[OLD_STEM]),
                documents={"README.md":"# Root\n",INDEX:"# Library\n\n## Regular\n\nold\n\n## Expert\n\nold\n",
                    CREATOR_PAGE:"# "+CREATOR+"\n\n## Regular\n\nold\n\n## Expert\n\nold\n",
                    f"{LIBRARY}/cursors/{OLD_STEM}.md":_placeholder(OLD_STEM)},
                completeManagedDocuments=True,unlisted=LIBRARY_UNLISTED_STEMS,typedIndexAbsent=True)
        def test_explicit_mode_and_exact_scope_only(self):
            env=dict(POINTIFY_LIBRARY_OPERATION="recover-legacy-reviewed-two",GITHUB_SHA="a"*40,GITHUB_WORKFLOW_SHA="a"*40,
                GITHUB_RUN_ATTEMPT="1",POINTIFY_LIBRARY_REVIEWED_SHA="a"*40,POINTIFY_LIBRARY_REVIEWED_CREATOR=OLD_ALIAS,
                POINTIFY_LIBRARY_REVIEWED_REVISION=REVIEWED_REVISION,POINTIFY_LIBRARY_REVIEWED_LEGACY_LIFT=LIFT_INTENT)
            reviewed_mode(env,"a"*40,(OLD_ALIAS,EXACT_SELECTION))
            for key in ("GITHUB_RUN_ATTEMPT","POINTIFY_LIBRARY_REVIEWED_LEGACY_LIFT","POINTIFY_LIBRARY_REVIEWED_REVISION"):
                with self.assertRaises(Unavailable): reviewed_mode(env|{key:""},"a"*40,(OLD_ALIAS,EXACT_SELECTION))
            with self.assertRaises(Unavailable): reviewed_mode(env,"a"*40,(OLD_ALIAS,{}))
        def test_whole_preflight_both_and_partial_failure(self):
            self.assertEqual(_preflight(self.before,self.old,self.missing),self.before)
            changed=deepcopy(self.before); changed["inventory"]["assets"].append(dict(name=MISSING_STEM+".png",id=5,sha256=MISSING_PNG,size=7))
            changed["inventory"]["assets"].sort(key=lambda r:r["name"])
            with self.assertRaises(Unavailable): _preflight(changed,self.old,self.missing)
            changed=deepcopy(self.before); changed["documents"][INDEX]+=OLD_STEM+"\n"
            with self.assertRaises(ReconciliationUnavailable): _preflight(changed,self.old,self.missing)
        def test_only_missing_upload_and_no_resume(self):
            release=Mock(); candidate=Mock(spec=ExactLegacyCandidate); candidate._staging_tip.return_value=None; release.release_id.return_value=OLD_RELEASE
            with self.assertRaises(Unavailable): _upload_missing(release,candidate,self.before,self.old,{},lambda:self.before)
            release.upload_asset.assert_not_called()
            # Synthetic bytes are never claimed as real source. Test only the actual
            # bounded upload seam with synthetic digests and reviewed missing stem.
            source=dict(png=b"fake PNG",profile=b"fake profile")
            expected=self.missing|{k+"Size":len(v) for k,v in source.items()}|{k+"Sha256":sha256(v).hexdigest() for k,v in source.items()}
            after=deepcopy(self.before); first=dict(name=MISSING_STEM+".png",id=3,sha256=expected["pngSha256"],size=expected["pngSize"])
            after["inventory"]["assets"].append(first); after["inventory"]["assets"].sort(key=lambda r:r["name"])
            self.before["inventory"]["assets"].sort(key=lambda r:r["name"])
            release.upload_asset.side_effect=[dict(first,state="uploaded",digest="sha256:"+first["sha256"],browser_download_url=ORIGIN+first["name"]),RuntimeError("fixture exit")]
            observer=Mock(side_effect=(self.before,after))
            with self.assertRaises(RuntimeError): _upload_missing(release,candidate,self.before,expected,source,observer)
            self.assertEqual([call.args[1] for call in release.upload_asset.call_args_list],[MISSING_STEM+".png",MISSING_STEM+".pointify"])
            release.upload_asset.reset_mock()
            with self.assertRaises(Unavailable): _upload_missing(release,candidate,self.before,expected,source,lambda:after)
            release.upload_asset.assert_not_called()
        def test_no_lift_without_reviewed_documents(self):
            regular=dict(complete=True,rows=[dict(row=dict(stem=OLD_STEM))])
            self.assertEqual(recovered_metadata_for_full_refresh(regular,{}, {},{OLD_STEM:_placeholder(OLD_STEM)}, {},{}),{})
            with self.assertRaises(Unavailable): recovered_metadata_for_full_refresh(regular,{}, {},{OLD_STEM:_placeholder(OLD_STEM)},
              {CREATOR_PAGE:OLD_STEM}, {})
        def test_only_exact_previously_moderated_override_in_full_renderer(self):
            from render_creator_github_files import render_public_cursor_library, Unavailable as RenderUnavailable
            other=next(iter(LIBRARY_UNLISTED_STEMS-{OLD_STEM}))
            stems=(OLD_STEM,other)
            assets={OLD_STEM+".png":OLD_PNG, OLD_STEM+".pointify":OLD_PROFILE,
                    other+".png":"a"*64,other+".pointify":"b"*64}
            rows=[dict(row=dict(kind="vector",stem=s,caption="Vector",publishedAt=None),
                       pngDigest=assets[s+".png"],profileDigest=assets[s+".pointify"]) for s in stems]
            regular=dict(complete=True,revision="fixture",rows=rows)
            expert=dict(complete=True,revision="fixture",rows=[])
            kwargs=dict(regular=regular,expert=expert,public_assets=assets,previous_stems=frozenset())
            self.assertNotIn(OLD_STEM,render_public_cursor_library(**kwargs)[0][INDEX])
            # Finite synthetic display label; not claimed as the real legacy name.
            files=render_public_cursor_library(**kwargs,recovered_metadata={OLD_STEM:("White Arrow",CREATOR)})[0]
            self.assertIn(OLD_STEM,files[INDEX]); self.assertNotIn(other,files[INDEX])
            self.assertIn(CREATOR,files[INDEX])
            with self.assertRaises(RenderUnavailable): render_public_cursor_library(**kwargs,recovered_metadata={other:("White Arrow",CREATOR)})
        def test_exact_docs_root_typed_index_guard_before_any_release_access(self):
            candidate=Mock(spec=ExactLegacyCandidate); candidate.main="a"*40
            candidate._tree_for.return_value="b"*40; candidate._subtree.return_value="c"*40
            candidate._entries.return_value={}
            self.assertTrue(_assert_no_typed_index(candidate))
            candidate._entries.assert_called_with("c"*40)
            release=Mock()
            for value in ({"type":"blob","sha":"d"*40},{"type":"tree"},None):
                candidate._entries.return_value={"community-cursor-event-index.json":value}
                with self.assertRaises(Unavailable): snapshot(candidate,release)
            candidate._subtree.return_value=None
            with self.assertRaises(Unavailable): snapshot(candidate,release)
            self.assertEqual(release.mock_calls,[])
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Tests))
    raise SystemExit(0 if result.wasSuccessful() and result.testsRun==6 else 1)
