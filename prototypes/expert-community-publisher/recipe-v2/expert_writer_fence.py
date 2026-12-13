"""Transactional guard for private V2 writes; not a public visibility decision."""
import re


def owner_marker_path(db, owner_key):
    if type(owner_key) is not str or not re.fullmatch(r"[0-9a-f]{64}", owner_key):
        raise ValueError("invalid trusted owner key")
    return db.path(f"communityAccountVisibility/{owner_key}")


def require_private_writes(rows, marker):
    """Only an explicit missing response or a known valid marker permits work."""
    matches = []
    for row in rows:
        found = row.get("found")
        if row.get("missing") == marker or (type(found) is dict and found.get("name") == marker):
            matches.append(row)
    if len(matches) != 1:
        raise PermissionError("owner write unavailable")
    row = matches[0]
    if row.get("missing") == marker and "found" not in row:
        return
    data = row.get("found", {}).get("fields")
    if ("missing" not in row and type(data) is dict and "state" in data
            and set(data) <= {"state", "revision"}
            and data["state"] in ({"stringValue": "visible"}, {"stringValue": "hidden"})):
        revision = data.get("revision")
        if "revision" not in data or (type(revision) is dict and set(revision) == {"integerValue"}
                and type(revision["integerValue"]) is str
                and re.fullmatch(r"0|[1-9][0-9]{0,18}", revision["integerValue"])):
            return
    raise PermissionError("owner write unavailable")
