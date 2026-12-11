"""Closed numeric Pointify generation recipe; production vocabulary is pinned with its model."""
from dataclasses import dataclass
import json
from typing import Protocol, TYPE_CHECKING

from expert_media_ingest import Reject, SHA256, require

if TYPE_CHECKING:
    from expert_staging import Rendered

MIME = {0: "image/png", 1: "image/gif"}
MAX_ID = 65535
MAX_SEED = 2**32 - 1
MAX_WIRE_BYTES = 256
KEYS = frozenset(("version", "slot", "format", "subject", "style", "palette", "motion", "seed", "confirmed"))


@dataclass(frozen=True, slots=True)
class Recipe:
    version: int
    format: int
    subject: int
    style: int
    palette: int
    motion: int
    seed: int

    @property
    def mime(self) -> str:
        return MIME[self.format]


@dataclass(frozen=True, slots=True)
class RecipeSpec:
    version: int
    model_sha256: str
    allowed: frozenset[tuple[int, int, int, int, int]]
    # (format, subject, style, palette, motion); tuples are measured supported combinations.

    def __post_init__(self):
        require(type(self.version) is int and 1 <= self.version <= MAX_ID
                and isinstance(self.model_sha256, str) and bool(SHA256.fullmatch(self.model_sha256))
                and type(self.allowed) is frozenset and 1 <= len(self.allowed) <= 4096, "invalid model policy")
        for entry in self.allowed:
            require(type(entry) is tuple and len(entry) == 5
                    and all(type(value) is int and 0 <= value <= MAX_ID for value in entry)
                    and entry[0] in MIME and (entry[4] == 0 if entry[0] == 0 else entry[4] > 0),
                    "invalid vocabulary entry")

    def parse_json(self, wire: bytes) -> tuple[int, Recipe]:
        require(type(wire) is bytes and 1 <= len(wire) <= MAX_WIRE_BYTES, "recipe request too large")

        def checked_pairs(pairs: list[tuple[str, object]]) -> dict:
            body = dict(pairs)
            require(len(body) == len(pairs), "duplicate recipe field")
            return body

        try:
            body = json.loads(wire.decode("ascii"), object_pairs_hook=checked_pairs)
        except (UnicodeError, json.JSONDecodeError, RecursionError):
            raise Reject("invalid recipe JSON") from None
        return self.parse(body)

    def parse(self, body: object) -> tuple[int, Recipe]:
        require(type(body) is dict and body.keys() == KEYS and body["confirmed"] is True,
                "exact recipe fields and explicit consent required")
        require(all(type(body[key]) is int for key in KEYS - {"confirmed"}), "recipe IDs must be integers")
        require(body["version"] == self.version and 1 <= body["slot"] <= 10
                and 0 <= body["seed"] <= MAX_SEED, "invalid recipe version, slot, or seed")
        ids = tuple(body[key] for key in ("format", "subject", "style", "palette", "motion"))
        require(ids in self.allowed, "unsupported recipe combination")
        return body["slot"], Recipe(self.version, *ids, body["seed"])


class RecipeRenderer(Protocol):
    def render(self, recipe: Recipe, *, expected_model_sha256: str) -> "Rendered":
        """Render from pinned server assets only; never read client strings, files or URLs."""
        ...
