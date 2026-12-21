"""Read-only witness of an actual Pointify Gallery App-triggered public update."""
import base64
import hashlib
import io
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile

REPO = "alroy214/Pointify"
API = f"https://api.github.com/repos/{REPO}"
ENV = os.environ
APP = "pointify-gallery-events[bot]"
WORKFLOW = ".github/workflows/community-cursor-library-event.yml"
RECEIPT = "pointify-public-gallery-event-receipt-v1"
DOCS = "docs/community-cursor-library"
TAG = "community-cursor-library"
MAX = 200_000
PAT = r"[a-f0-9]{40}"
HEX = r"[a-f0-9]{64}"


class Unverified(Exception):
    pass


def require(condition, reason):
    if not condition:
        raise Unverified(reason)


class SafeRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, newurl):
        u = urllib.parse.urlsplit(newurl)
        require(u.scheme == "https" and not u.username and not u.password
                and not u.port and (u.hostname in {"github.com", "api.github.com"}
                or (u.hostname or "").endswith((".githubusercontent.com", ".blob.core.windows.net"))),
                "unexpected transfer host")
        moved = super().redirect_request(request, fp, code, message, headers, newurl)
        for name in tuple(moved.headers):
            if name.lower() == "authorization":
                moved.remove_header(name)
        return moved


HTTP = urllib.request.build_opener(SafeRedirect())


def get(url, *, private=False, missing=False, limit=MAX):
    headers = {"User-Agent": "Pointify-live-gallery-read-only-proof", "Accept": "application/vnd.github+json"}
    if private:
        require(url.startswith(API + "/"), "unexpected authenticated target")
        headers["Authorization"] = "Bearer " + ENV.get("GH_TOKEN", "")
    try:
        with HTTP.open(urllib.request.Request(url, headers=headers), timeout=15) as response:
            data = response.read(limit + 1)
            require(len(data) <= limit, "bounded transfer exceeded")
            return data
    except urllib.error.HTTPError as error:
        if missing and error.code == 404:
            return None
        raise Unverified("required public or Actions evidence could not be read") from None
    except urllib.error.URLError:
        raise Unverified("required evidence request timed out") from None


def api(path, **kwargs):
    value = get(API + path, **kwargs)
    return None if value is None else json.loads(value)


def file(path, ref, *, missing=False):
    row = api(f"/contents/{path}?ref={ref}", missing=missing)
    if row is None:
        return None
    require(row["type"] == "file" and row["encoding"] == "base64", "unrecognized GitHub file response")
    return base64.b64decode(row["content"]).decode()


def ledger(ref, release_id):
    body = json.loads(file(f"{DOCS}/asset-index.json", ref))
    require(body["schema"] == 1 and body["release"] == release_id, "public ledger release mismatch")
    rows = body["assets"]
    require(isinstance(rows, list) and len(rows) <= 200, "invalid ledger length")
    by_name = {row["name"]: row for row in rows}
    require(len(by_name) == len(rows), "duplicate public ledger entry")
    return by_name


def witness(run_id):
    run = api(f"/actions/runs/{run_id}", private=True)
    require(run["id"] == run_id and run["repository"]["id"] == 1485379041 and
            run["path"] == WORKFLOW and run["workflow_id"] == 461955289 and
            run["head_branch"] == "main" and run["event"] == "workflow_dispatch" and run["run_attempt"] == 1 and
            run["actor"]["login"] == APP and run["actor"]["id"] == 371642217 and
            run["triggering_actor"]["login"] == APP and run["conclusion"] == "success",
            "the selected run is not a successful main Gallery App event")
    jobs = api(f"/actions/runs/{run_id}/attempts/1/jobs?per_page=50", private=True)["jobs"]
    require(any(job["name"] == "stage-public-gallery" and job["conclusion"] == "success" for job in jobs),
            "dispatch was verified, but no real event-driven gallery writer job succeeded")
    entries = api(f"/actions/runs/{run_id}/artifacts?per_page=50", private=True)["artifacts"]
    entries = [row for row in entries if row["name"] == RECEIPT and not row["expired"]]
    require(len(entries) == 1 and entries[0]["size_in_bytes"] <= 16_384,
            "the writer emitted no exact committed-operation proof receipt")
    asset = entries[0]
    archive = get(f"{API}/actions/artifacts/{int(asset['id'])}/zip", private=True, limit=16_384)
    require(asset.get("digest") == "sha256:" + hashlib.sha256(archive).hexdigest(),
            "event receipt archive digest mismatch")
    with zipfile.ZipFile(io.BytesIO(archive)) as zipped:
        require(zipped.namelist() == ["receipt.json"] and zipped.getinfo("receipt.json").file_size <= 8192,
                "event receipt archive layout is invalid")
        receipt = json.loads(zipped.read("receipt.json"))
    fields = {"schema", "run", "source", "operation", "stem", "before", "after"}
    require(set(receipt) == fields and receipt["schema"] == 1 and receipt["run"] == run_id and
            receipt["source"] == run["head_sha"] and receipt["operation"] in {"publish", "hide", "delete"} and
            re.fullmatch("cursor-" + HEX, receipt["stem"]) and all(re.fullmatch(PAT, receipt[k]) for k in ("before", "after")) and
            receipt["before"] != receipt["after"],
            "event receipt does not bind an exact public operation")
    return receipt


def main():
    value = ENV.get("SOURCE_RUN", "")
    require(re.fullmatch(r"[1-9][0-9]{1,14}", value), "select an exact source run")
    r = witness(int(value))
    stem, before, after = r["stem"], r["before"], r["after"]
    head = api("/git/ref/heads/main")["object"]["sha"]
    require(head == after, "the receipt's new catalog is not publicly served on main")
    commit = api(f"/git/commits/{after}")
    require(any(parent["sha"] == before for parent in commit["parents"]), "the audited publication is not a direct main transition")
    release = api(f"/releases/tags/{TAG}")
    require(not release["draft"] and release["prerelease"] and release["tag_name"] == TAG,
            "the fixed public gallery release is not available")
    prior, current = ledger(before, release["id"]), ledger(after, release["id"])
    old_index, index = file(f"{DOCS}/README.md", before), file(f"{DOCS}/README.md", after)
    old_page = file(f"{DOCS}/cursors/{stem}.md", before, missing=True)
    page = file(f"{DOCS}/cursors/{stem}.md", after, missing=True)
    matches = {row["name"]: row for row in release["assets"] if row["name"].startswith(stem + ".")}
    names = {stem + ".png", stem + ".pointify"}
    if r["operation"] == "publish":
        require(stem not in old_index and old_page is None and not names & prior.keys() and
                stem in index and page is not None and names == matches.keys() and names <= current.keys(),
                "publishing did not produce the same cursor in the public index, page and downloads")
        for name in sorted(names):
            row, entry = matches[name], current[name]
            url = f"https://github.com/{REPO}/releases/download/{TAG}/{name}"
            require(row["id"] == entry["id"] and row["size"] == entry["size"] and
                    row["digest"] == "sha256:" + entry["sha256"] and row["browser_download_url"] == url and
                    url in page and hashlib.sha256(get(url, limit=2_000_000)).hexdigest() == entry["sha256"],
                    "anonymous public download is missing or differs from the exact ledger asset")
    else:
        require(stem in old_index and old_page is not None and names <= prior.keys() and
                stem not in index and page is None and not matches and not names & current.keys(),
                "retirement did not remove the formerly public cursor and both assets")
        for name in sorted(names):
            url = f"https://github.com/{REPO}/releases/download/{TAG}/{name}"
            require(get(url, missing=True, limit=2_000_000) is None,
                    "a formerly public download remains accessible")
    require(api("/git/ref/heads/main")["object"]["sha"] == after, "public main advanced during observational verification")
    print("Verified exact App event, committed operation receipt, public main and anonymous asset evidence.")


if __name__ == "__main__":
    try:
        main()
    except Unverified as exc:
        sys.exit(f"UNVERIFIED: {exc}.")
    except (KeyError, TypeError, ValueError, OSError, zipfile.BadZipFile):
        sys.exit("UNVERIFIED: malformed or incomplete live evidence.")
