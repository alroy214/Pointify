"""Trusted public-render receipt rehearsal: there is no uploaded-media entrypoint."""
from dataclasses import dataclass
from hashlib import sha256
from secrets import token_urlsafe
from threading import RLock
from time import monotonic
from typing import Callable, Protocol

from expert_media_ingest import (
    MAX_BYTES, MIMES, SHA256, UID, MediaReview, Principal, ExpertStore,
    _hotspot, _verify_actual, publish_expert_media, require,
)

from expert_recipe import RecipeRenderer, RecipeSpec

RECEIPT_TTL = 900.0
MAX_ACTIVE_PER_OWNER = 2
MAX_ACTIVE_GLOBAL = 128
MAX_PROMPT_BYTES = 800


@dataclass(frozen=True, slots=True)
class Rendered:
    payload: bytes
    hotspot_x: float
    hotspot_y: float


class TrustedRenderer(Protocol):
    def render(self, prompt: str, mime: str) -> Rendered: ...


@dataclass(frozen=True, slots=True)
class CurrentAccess:
    create_allowed: bool
    owner_hold: bool


@dataclass(frozen=True, slots=True)
class Reviewed:
    receipt: str
    design_id: str
    revision: str
    mime: str
    payload: bytes
    sha256: str
    width: int
    height: int
    hotspot_x: float
    hotspot_y: float
    frame_count: int
    cycle_ms: int


@dataclass(frozen=True, slots=True)
class _Ticket:
    uid: str
    until: float
    review: Reviewed


class ExpertPublicStaging:
    """Process-local proof of contract. Durable production staging belongs in the publish transaction."""

    def __init__(self, renderer: TrustedRenderer | None, access: Callable[[str], CurrentAccess],
                 clock: Callable[[], float] = monotonic, *,
                 recipe_renderer: RecipeRenderer | None = None,
                 recipe_spec: RecipeSpec | None = None,
                 resolve_revision: Callable[[str, int], str] | None = None):
        require((renderer is not None and recipe_renderer is None and recipe_spec is None and resolve_revision is None)
                or (renderer is None and recipe_renderer is not None and isinstance(recipe_spec, RecipeSpec)
                    and callable(resolve_revision)), "select exactly one generation policy")
        self._renderer = renderer
        self._recipe_renderer = recipe_renderer
        self._recipe_spec = recipe_spec
        self._resolve_revision = resolve_revision
        self._access = access
        self._clock = clock
        self._lock = RLock()
        self._tickets: dict[str, _Ticket] = {}
        self._inflight: set[str] = set()

    @staticmethod
    def _owner(principal: Principal) -> str:
        require(principal.email_verified is True and isinstance(principal.uid, str)
                and bool(UID.fullmatch(principal.uid)) and principal.uid not in (".", ".."),
                "verified owner required")
        return principal.uid

    def _check_access(self, uid: str) -> None:
        access = self._access(uid)
        require(access.create_allowed is True and access.owner_hold is False, "public Expert unavailable")

    def _expire(self) -> None:
        now = self._clock()
        for receipt in [key for key, entry in self._tickets.items() if now >= entry.until]:
            del self._tickets[receipt]

    def generate(self, principal: Principal, *, slot: int, revision: str, prompt: str,
                 mime: str, confirmed_online_generation: bool) -> Reviewed:
        uid = self._owner(principal)
        self._check_access(uid)
        require(type(slot) is int and 1 <= slot <= 10 and isinstance(revision, str)
                and 0 < len(revision) <= 128 and isinstance(mime, str) and mime in MIMES, "invalid request")
        require(confirmed_online_generation is True and isinstance(prompt, str)
                and 0 < len(prompt.strip()) <= MAX_PROMPT_BYTES
                and 0 < len(prompt.encode("utf-8")) <= MAX_PROMPT_BYTES, "explicit online generation required")
        require(self._renderer is not None, "text generation is disabled")
        return self._generate_review(uid, slot, revision, mime, lambda: self._renderer.render(prompt, mime))

    def generate_recipe(self, principal: Principal, *, wire: bytes) -> Reviewed:
        uid = self._owner(principal)
        self._check_access(uid)
        require(self._recipe_renderer is not None and self._recipe_spec is not None
                and self._resolve_revision is not None, "typed recipe route unavailable")
        slot, recipe = self._recipe_spec.parse_json(wire)
        # Resolve the current private draft revision on the server; no user strings in this request.
        revision = self._resolve_revision(uid, slot)
        require(isinstance(revision, str) and 0 < len(revision) <= 128, "invalid draft revision")
        return self._generate_review(uid, slot, revision, recipe.mime, lambda: self._recipe_renderer.render(
            recipe, expected_model_sha256=self._recipe_spec.model_sha256))

    def _generate_review(self, uid: str, slot: int, revision: str, mime: str,
                         render: Callable[[], Rendered]) -> Reviewed:
        with self._lock:
            self._expire()
            require(uid not in self._inflight and len(self._tickets) + len(self._inflight) < MAX_ACTIVE_GLOBAL
                    and sum(entry.uid == uid for entry in self._tickets.values()) < MAX_ACTIVE_PER_OWNER,
                    "generation capacity reached")
            self._inflight.add(uid)
        try:
            # Trusted dependency only: no user-supplied format bytes or URI are read by this service.
            rendered = render()
            payload = rendered.payload
            require(type(payload) is bytes and 0 < len(payload) <= MAX_BYTES
                    and _hotspot(rendered.hotspot_x) and _hotspot(rendered.hotspot_y), "invalid renderer result")
            actual = _verify_actual(payload, mime)
            self._check_access(uid)
            reviewed = Reviewed(
                token_urlsafe(32), f"{uid}_{slot}", revision, mime, payload, sha256(payload).hexdigest(),
                actual.width, actual.height, rendered.hotspot_x, rendered.hotspot_y,
                len(actual.frame_delays_ms) or 1, sum(actual.frame_delays_ms),
            )
            with self._lock:
                self._tickets[reviewed.receipt] = _Ticket(uid, self._clock() + RECEIPT_TTL, reviewed)
            return reviewed
        finally:
            with self._lock:
                self._inflight.remove(uid)

    def publish(self, principal: Principal, *, receipt: str, reviewed_sha256: str,
                confirmed_publication: bool, store: ExpertStore) -> str:
        uid = self._owner(principal)
        self._check_access(uid)
        require(confirmed_publication is True and isinstance(receipt, str) and 0 < len(receipt) <= 64
                and isinstance(reviewed_sha256, str) and bool(SHA256.fullmatch(reviewed_sha256)),
                "explicit publication review required")
        with self._lock:
            self._expire()
            ticket = self._tickets.get(receipt)
            require(ticket is not None and ticket.uid == uid, "receipt unavailable")
            r = ticket.review
            require(r.sha256 == reviewed_sha256, "review digest changed")
            review = MediaReview(r.design_id, r.revision, receipt, r.mime, r.payload, r.sha256,
                                 r.width, r.height, r.hotspot_x, r.hotspot_y, r.frame_count, r.cycle_ms)

            def authorized(actor: Principal, design: str, revision: str, digest: str, token: str) -> bool:
                return (actor.uid, design, revision, digest, token) == (
                    ticket.uid, r.design_id, r.revision, r.sha256, r.receipt)

            publish_expert_media(principal, review, store, authorize_source=authorized)
            del self._tickets[receipt]
            return r.design_id
