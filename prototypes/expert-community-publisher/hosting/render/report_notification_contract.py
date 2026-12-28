"""Inert contract for owner-only community report notifications.

No network, Firestore access, credential handling, or live route is mounted.
The eventual trusted backend must verify authenticated ownership of the committed
report, atomically allocate a durable opaque notification ID, and reserve the
one delivery attempt before using these helpers. A caller-supplied ID or state
is never by itself evidence of authorization. The private repository/installation
IDs and app credentials are protected deployment configuration, not public source.
"""

import re
from dataclasses import dataclass
from enum import Enum

TITLE = "New Pointify community report"
NOTIFICATION_ID = re.compile(r"[0-9a-f]{32}")
REPOSITORY_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,99}")
OWNER_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9-]{0,38}")


def _valid_id(value):
    return type(value) is int and value > 0


@dataclass(frozen=True)
class PrivateModerationScope:
    """Independently verified exact scope from trusted startup configuration.

    Never instantiate this from the report request or untrusted API response.
    """
    installation_id: int
    repository_id: int
    owner: str
    repository_name: str

    def __post_init__(self):
        if not _valid_id(self.installation_id) or not _valid_id(self.repository_id):
            raise ValueError("verified installation and repository IDs required")
        if type(self.owner) is not str or not OWNER_NAME.fullmatch(self.owner):
            raise ValueError("owner required")
        if (type(self.repository_name) is not str or not REPOSITORY_NAME.fullmatch(self.repository_name)
                or self.repository_name.casefold() == "pointify"):
            raise ValueError("distinct private repository required")

    @property
    def full_name(self):
        return f"{self.owner}/{self.repository_name}"

    @property
    def repository_url(self):
        return f"https://api.github.com/repos/{self.full_name}"

    @property
    def issues_url(self):
        return self.repository_url + "/issues"


class DeliveryState(Enum):
    RESERVED = "reserved"  # Durable one-time reservation, before the first write.
    DELIVERED = "delivered"
    UNKNOWN = "unknown"  # Reconcile by opaque receipt; never create again blindly.


def installation_request(scope):
    """Token request scoped to one independently verified repository ID."""
    return {"repository_ids": [scope.repository_id], "permissions": {"issues": "write"}}


def valid_installation_scope(response, scope):
    """Accept only an explicit private, exact, singleton installation scope."""
    if type(response) is not dict:
        return False
    permissions = response.get("permissions")
    if permissions not in ({"issues": "write"}, {"issues": "write", "metadata": "read"}):
        return False
    repositories = response.get("repositories")
    if type(repositories) is not list or len(repositories) != 1:
        return False
    repository = repositories[0]
    return (
        type(repository) is dict
        and type(repository.get("id")) is int
        and repository["id"] == scope.repository_id
        and repository.get("full_name") == scope.full_name
        and repository.get("private") is True
    )


def issue_payload(scope, notification_id, state):
    """Use only a server-generated opaque receipt from a RESERVED ledger entry.

    The body intentionally excludes the Firebase path, user UID, reason,
    design title, image, report text, and any other personal data. The owner
    reads the authorized moderation record privately. UNKNOWN and DELIVERED
    must not issue a second creation request.
    """
    if type(notification_id) is not str or not NOTIFICATION_ID.fullmatch(notification_id):
        raise ValueError("opaque notification ID required")
    if state is not DeliveryState.RESERVED:
        return None
    return {
        "title": TITLE,
        "body": (
            "A new Pointify community report is available for owner review.\n\n"
            f"Notification reference: \x60{notification_id}\x60"
        ),
        "assignees": [scope.owner],
    }


def valid_created_issue(response, scope, notification_id):
    """Check successful creation/readback before marking a delivery complete."""
    if type(response) is not dict:
        return False
    expected = issue_payload(scope, notification_id, DeliveryState.RESERVED)
    number = response.get("number")
    assignees = response.get("assignees")
    return (
        type(number) is int and number > 0
        and response.get("repository_url") == scope.repository_url
        and response.get("html_url") == f"https://github.com/{scope.full_name}/issues/{number}"
        and response.get("title") == expected["title"]
        and response.get("body") == expected["body"]
        and type(assignees) is list
        and len(assignees) == 1
        and type(assignees[0]) is dict
        and assignees[0].get("login") == scope.owner
    )
