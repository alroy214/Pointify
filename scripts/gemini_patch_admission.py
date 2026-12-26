"""Inert Pointify patch admission. No filesystem, network, subprocess or Git writes.

A trusted caller supplies approval and exact regular-file preimages from a pinned
Git tree, not from the model. Acceptance means reviewable text only, never safe
code or permission to execute, merge, sign or publish. No CLI or workflow hook.
"""
from dataclasses import dataclass
from hashlib import sha1, sha256
import re
import unicodedata

REPOSITORY = 'alroy214/Pointify'
MAX_BYTES = 64 * 1024
MAX_BASE_BYTES = 512 * 1024
MAX_FILES = 8
MAX_HUNKS = 32
MAX_LINES = 2000
TASK = re.compile(r'[a-z0-9][a-z0-9-]{0,47}')
SHA = re.compile(r'[0-9a-f]{40}')
PATH = re.compile(r'(?:app|community-feature)/src/(?:main|test|androidTest|communityTablet)/[A-Za-z0-9_/-]+\.(?:kt|java|xml)')
PROTECTED = re.compile(r'(?:secret|credential|token|password|keystore|signing|release|updat|permission|manifest|security|auth|account|firebase|workflow|entitlement)', re.I)
HEADER = re.compile(r'diff --git a/(\S+) b/(\S+)')
INDEX = re.compile(r'index ([0-9a-f]{7,40})\.\.([0-9a-f]{7,40}) 100644')
HUNK = re.compile(r'@@ -(0|[1-9][0-9]{0,5})(?:,(0|[1-9][0-9]{0,5}))? \+(0|[1-9][0-9]{0,5})(?:,(0|[1-9][0-9]{0,5}))? @@')


class Rejected(ValueError):
    """No untrusted patch content is included in failures."""


@dataclass(frozen=True)
class BaseFile:
    mode: str
    text: bytes


@dataclass(frozen=True)
class Approval:
    repository: str
    base_sha: str
    task_id: str
    target_ref: str
    files: tuple  # Explicit (path, BaseFile) pairs verified by trusted caller.


@dataclass(frozen=True)
class Candidate:
    repository: str
    base_sha: str
    task_id: str
    target_ref: str
    patch_sha256: str
    results: tuple  # (path, old SHA256, new SHA256); no payload or write capability.


def _require(condition):
    if not condition:
        raise Rejected('Patch admission rejected')


def _text(raw, maximum):
    _require(type(raw) is bytes and 0 < len(raw) <= maximum and raw.endswith(b'\n'))
    try:
        value = raw.decode('utf-8', errors='strict')
    except UnicodeError:
        raise Rejected('Patch admission rejected') from None
    _require(all(c in ('\n', '\t') or unicodedata.category(c)[0] != 'C' for c in value))
    return value[:-1].split('\n')


def _path(path):
    _require(type(path) is str and len(path) <= 240 and PATH.fullmatch(path) is not None)
    _require(all(segment not in ('', '.', '..') for segment in path.split('/')))
    _require(PROTECTED.search(path) is None)
    return path


def _blob(raw):
    # Git SHA-1 object identity for optional standard diff index metadata.
    return sha1(b'blob ' + str(len(raw)).encode('ascii') + b'\0' + raw).hexdigest()


def _pos(start, count):
    _require(start > 0 or count == 0)
    return start if count == 0 else start - 1


def admit(approval, proposal, *, observed_base):
    """Return only a hash-bound candidate; caller must review resulting diff.

    observed_base and approval must independently be obtained by the trusted
    caller from Git and the task approval. Never treat model input as either.
    """
    _require(type(approval) is Approval and approval.repository == REPOSITORY)
    _require(type(approval.base_sha) is str and SHA.fullmatch(approval.base_sha) is not None)
    _require(type(observed_base) is str and observed_base == approval.base_sha)
    _require(type(approval.task_id) is str and TASK.fullmatch(approval.task_id) is not None)
    _require(approval.task_id not in ('main', 'stable', 'release'))
    _require(approval.target_ref == 'refs/heads/review/gemini-' + approval.task_id)
    _require(type(approval.files) is tuple and 0 < len(approval.files) <= MAX_FILES)
    files = {}
    for pair in approval.files:
        _require(type(pair) is tuple and len(pair) == 2)
        path, base = pair
        _path(path)
        _require(path not in files and type(base) is BaseFile and base.mode == '100644')
        _text(base.text, MAX_BASE_BYTES)
        files[path] = base.text
    _require(type(proposal) is dict and set(proposal) == {'repository', 'base_sha', 'task_id', 'target_ref', 'force', 'patch'})
    _require(proposal['repository'] == approval.repository and proposal['base_sha'] == approval.base_sha)
    _require(proposal['task_id'] == approval.task_id and proposal['target_ref'] == approval.target_ref and proposal['force'] is False)
    patch = proposal['patch']
    lines = _text(patch, MAX_BYTES)
    _require(len(lines) <= MAX_LINES)
    i, total_hunks = 0, 0
    results = {}
    while i < len(lines):
        header = HEADER.fullmatch(lines[i])
        _require(header is not None)
        path = _path(header.group(1))
        _require(header.group(2) == path and path in files and path not in results)
        i += 1
        index = INDEX.fullmatch(lines[i]) if i < len(lines) else None
        if index is not None:
            i += 1
        _require(i + 2 < len(lines) and lines[i] == '--- a/' + path and lines[i + 1] == '+++ b/' + path)
        i += 2
        old = _text(files[path], MAX_BASE_BYTES)
        output = []
        cursor = 0
        file_hunks = 0
        changed = False
        while i < len(lines) and not lines[i].startswith('diff --git '):
            hunk = HUNK.fullmatch(lines[i])
            _require(hunk is not None)
            a, ac, b, bc = (int(value) if value is not None else 1 for value in hunk.groups())
            start = _pos(a, ac)
            _require(cursor <= start <= len(old) and start + ac <= len(old))
            output.extend(old[cursor:start])
            cursor = start
            _require(_pos(b, bc) == len(output))
            i += 1
            old_count = new_count = 0
            hunk_changed = False
            while old_count < ac or new_count < bc:
                _require(i < len(lines) and bool(lines[i]) and lines[i][0] in ' +-')
                marker, body = lines[i][0], lines[i][1:]
                i += 1
                if marker in ' -':
                    _require(old_count < ac and cursor < len(old) and old[cursor] == body)
                    cursor += 1
                    old_count += 1
                if marker in ' +':
                    _require(new_count < bc)
                    output.append(body)
                    new_count += 1
                hunk_changed |= marker != ' '
            _require(hunk_changed)
            changed |= hunk_changed
            file_hunks += 1
            total_hunks += 1
            _require(total_hunks <= MAX_HUNKS)
        _require(file_hunks > 0 and changed)
        output.extend(old[cursor:])
        new = ('\n'.join(output) + '\n').encode('utf-8')
        _require(new != files[path] and len(new) <= MAX_BASE_BYTES and bool(output))
        if index is not None:
            _require(_blob(files[path]).startswith(index.group(1)) and _blob(new).startswith(index.group(2)))
        results[path] = (path, sha256(files[path]).hexdigest(), sha256(new).hexdigest())
        _require(len(results) <= MAX_FILES)
    _require(bool(results))
    return Candidate(REPOSITORY, approval.base_sha, approval.task_id, approval.target_ref,
                     sha256(patch).hexdigest(), tuple(results[path] for path in sorted(results)))
