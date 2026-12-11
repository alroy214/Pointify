"""Offline review-only Expert media ingest. Does not implement or claim origin attestation."""

from __future__ import annotations

from dataclasses import dataclass
import binascii
import hashlib
import hmac
import io
import math
import re
import struct
from typing import Callable, Protocol
import zlib

from PIL import Image

MAX_BYTES = 256 * 1024
MAX_SIDE = 128
MAX_FRAMES = 24
MAX_CYCLE_MS = 12_000
MIN_DELAY_MS = 125
MAX_DELAY_MS = 2_000
PNG = "image/png"
GIF = "image/gif"
MIMES = frozenset((PNG, GIF))
SHA256 = re.compile(r"[0-9a-f]{64}")
UID = re.compile(r"[^/\x00-\x1f\x7f]{1,128}")
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"


class Reject(ValueError):
    """Publication refused. Do not surface uploaded payload or trust receipts in logs."""


def require(ok: bool, message: str) -> None:
    if not ok:
        raise Reject(message)


@dataclass(frozen=True, slots=True)
class MediaReview:
    design_id: str
    revision: str
    receipt: str
    mime: str
    payload: bytes
    sha256: str
    canvas_width: int
    canvas_height: int
    hotspot_x: float
    hotspot_y: float
    frame_count: int
    cycle_ms: int


@dataclass(frozen=True, slots=True)
class Principal:
    # Constructed from trusted authenticated transport, never from the submitted body.
    uid: str
    email_verified: bool


@dataclass(frozen=True, slots=True)
class Reservation:
    design_id: str
    owner_uid: str
    revision: str
    sha256: str
    hotspot_x: float
    hotspot_y: float
    explicitly_confirmed: bool
    vector_only_draft: bool
    already_has_expert_media: bool


@dataclass(frozen=True, slots=True)
class Actual:
    width: int
    height: int
    frame_delays_ms: tuple[int, ...]


@dataclass(frozen=True, slots=True)
class Gate:
    reservation: Reservation
    media_enabled: bool
    community_enabled: bool
    community_writes_enabled: bool
    actor_is_pilot: bool
    cleanup_hold_active: bool


class ExpertTransaction(Protocol):
    def read_gate(self, principal_uid: str, design_id: str) -> Gate: ...
    def server_timestamp(self) -> object: ...
    def commit_validated_publication(self, reservation: Reservation, media: dict) -> None:
        """Stage draft->published and create-only immutable child in *one* transaction."""
        ...


class ExpertStore(Protocol):
    def transaction(self, operation: Callable[[ExpertTransaction], None]) -> None:
        """Invoke operation in a retryable atomic transaction; apply no writes on exceptions."""
        ...


Authorizer = Callable[[Principal, str, str, str, str], bool]


def _canvas(w: int, h: int) -> None:
    require(1 <= w <= MAX_SIDE and 1 <= h <= MAX_SIDE, "invalid canvas")


def _hotspot(value: float) -> bool:
    return type(value) in (float, int) and math.isfinite(value) and 0 <= value < 1


def _rows(w: int, h: int, bits: int, interlace: int) -> int:
    if interlace == 0:
        return h * (1 + (w * bits + 7) // 8)
    size = 0
    for x, y, dx, dy in ((0, 0, 8, 8), (4, 0, 8, 8), (0, 4, 4, 8), (2, 0, 4, 4),
                          (0, 2, 2, 4), (1, 0, 2, 2), (0, 1, 1, 2)):
        cols, lines = (w - x + dx - 1) // dx, (h - y + dy - 1) // dy
        if cols and lines:
            size += lines * (1 + (cols * bits + 7) // 8)
    return size


def _png_preflight(source: bytes) -> Actual:
    require(source.startswith(PNG_MAGIC), "format differs from media type")
    i = 8
    count = 0
    w = h = expected = 0
    idat = bytearray()
    seen = set()
    active_idat = False
    idat_closed = False
    fixed_safe = {b"sRGB": 1, b"gAMA": 4, b"cHRM": 32, b"pHYs": 9}
    while i < len(source):
        count += 1
        require(count <= 64 and i + 12 <= len(source), "invalid PNG chunk boundary")
        length, kind = struct.unpack_from(">I4s", source, i)
        end = i + 12 + length
        require(end <= len(source), "truncated PNG chunk")
        chunk = source[i + 8:end - 4]
        crc = struct.unpack_from(">I", source, end - 4)[0]
        require(binascii.crc32(kind + chunk) == crc, "invalid PNG checksum")
        i = end
        require(kind == b"IHDR" if count == 1 else kind != b"IHDR", "invalid PNG header")
        if active_idat and kind != b"IDAT":
            idat_closed = True
        if kind == b"IHDR":
            require(length == 13, "invalid PNG header length")
            w, h, depth, mode, comp, filt, interlace = struct.unpack(">IIBBBBB", chunk)
            _canvas(w, h)
            legal = {0: (1, 2, 4, 8, 16), 2: (8, 16), 3: (1, 2, 4, 8), 4: (8, 16), 6: (8, 16)}
            channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}
            require(mode in legal and depth in legal[mode] and comp == filt == 0 and interlace <= 1,
                    "unsupported PNG structure")
            expected = _rows(w, h, channels[mode] * depth, interlace)
        elif kind == b"IDAT":
            require(not idat_closed, "non-contiguous PNG pixels")
            active_idat = True
            idat.extend(chunk)
        elif kind == b"IEND":
            require(length == 0 and i == len(source) and bool(idat), "invalid PNG trailer")
            stream = zlib.decompressobj()
            try:
                out = stream.decompress(idat, expected + 1)
            except zlib.error as exc:
                raise Reject("invalid PNG compressed pixels") from exc
            require(len(out) == expected and stream.eof and not stream.unused_data and not stream.unconsumed_tail,
                    "PNG decompression exceeds canvas or stream is invalid")
            return Actual(w, h, ())
        else:
            require(kind not in seen and not active_idat, "unexpected PNG ancillary position")
            if kind in fixed_safe:
                require(length == fixed_safe[kind], "invalid PNG numeric metadata")
            elif kind == b"PLTE":
                require(length % 3 == 0 and 3 <= length <= 768, "invalid PNG palette")
            elif kind == b"tRNS":
                require(1 <= length <= 256, "invalid PNG transparency data")
            else:
                raise Reject("unsupported PNG extension")
        seen.add(kind)
    raise Reject("missing PNG trailer")


class _GifReader:
    def __init__(self, data: bytes):
        self.data = data
        self.i = 0
        self.blocks = 0

    def take(self, n: int) -> bytes:
        require(self.i + n <= len(self.data), "truncated GIF structure")
        answer = self.data[self.i:self.i + n]
        self.i += n
        return answer

    def byte(self) -> int:
        return self.take(1)[0]

    def palette_size(self, packed: int) -> int:
        if not packed & 128:
            return 0
        size = 1 << ((packed & 7) + 1)
        self.take(3 * size)
        return size

    def image_data(self) -> bytes:
        value = bytearray()
        while n := self.byte():
            self.blocks += 1
            require(self.blocks <= 4096, "GIF sub-block limit")
            value.extend(self.take(n))
        return bytes(value)


def _gif_lzw(data: bytes, bits: int, pixels: int, palette: int) -> None:
    # Check exact output size and literal indices without allocating expanded pixel strings.
    reset, stop = 1 << bits, (1 << bits) + 1
    width, next_code, last = bits + 1, stop + 1, None
    table = [1] * 4096
    total = position = 0
    require(bool(data), "empty GIF image data")
    started = False
    while position + width <= len(data) * 8:
        octet, shift = divmod(position, 8)
        value = int.from_bytes(data[octet:octet + 3], "little") >> shift & ((1 << width) - 1)
        position += width
        if value == reset:
            width, next_code, last = bits + 1, stop + 1, None
            started = True
            continue
        require(started, "GIF LZW stream is missing a reset")
        if value == stop:
            require(total == pixels, "GIF pixel count mismatch")
            tail = len(data) * 8 - position
            require(tail <= 7 and (tail == 0 or data[-1] >> (8 - tail) == 0),
                    "GIF has trailing compressed data")
            return
        if value < reset:
            require(value < palette, "GIF palette index out of bounds")
        else:
            require(last is not None and value <= next_code and (value < next_code or next_code < 4096),
                    "invalid GIF LZW code")
        length = table[value] if value < next_code else table[last] + 1
        total += length
        require(total <= pixels, "GIF decompression exceeds canvas")
        if last is not None and next_code < 4096:
            table[next_code] = table[last] + 1
            next_code += 1
            if next_code == 1 << width and width < 12:
                width += 1
        last = value
    raise Reject("GIF LZW stream is missing its end code")


def _gif_preflight(source: bytes) -> Actual:
    r = _GifReader(source)
    require(r.take(6) in (b"GIF87a", b"GIF89a"), "format differs from media type")
    w, h, packed, _, _ = struct.unpack("<HHBBB", r.take(7))
    _canvas(w, h)
    global_palette = r.palette_size(packed)
    delays: list[int] = []
    pending: int | None = None
    transparent_index: int | None = None
    loop_seen = False
    while r.i < len(source):
        kind = r.byte()
        if kind == 0x3B:
            require(r.i == len(source) and pending is None and 2 <= len(delays) <= MAX_FRAMES,
                    "invalid GIF trailer or frame count")
            return Actual(w, h, tuple(delays))
        if kind == 0x21:
            extension = r.byte()
            if extension == 0xF9:
                require(pending is None and r.byte() == 4, "invalid GIF frame control")
                flags, delay_cs, color = struct.unpack("<BHB", r.take(4))
                require(not flags & 0xE2 and (flags >> 2 & 7) <= 3 and r.byte() == 0,
                        "unsupported GIF frame control")
                transparent_index = color if flags & 1 else None
                pending = delay_cs * 10
                require(MIN_DELAY_MS <= pending <= MAX_DELAY_MS, "unsupported GIF frame timing")
            elif extension == 0xFF:
                require(not loop_seen and not delays and pending is None and r.byte() == 11
                        and r.take(11) in (b"NETSCAPE2.0", b"ANIMEXTS1.0")
                        and r.byte() == 3 and r.byte() == 1, "unsupported GIF application extension")
                r.take(2)
                require(r.byte() == 0, "invalid GIF loop terminator")
                loop_seen = True
            else:
                raise Reject("unsupported GIF extension")
            continue
        require(kind == 0x2C and pending is not None and len(delays) < MAX_FRAMES, "invalid GIF frame")
        x, y, width, height, image_flags = struct.unpack("<HHHHB", r.take(9))
        require(width > 0 and height > 0 and x + width <= w and y + height <= h,
                "GIF frame extends beyond canvas")
        require(not image_flags & 0x18, "GIF image reserved flags")
        palette = r.palette_size(image_flags) or global_palette
        require(transparent_index is None or transparent_index < palette,
                "GIF transparent palette index out of bounds")
        bits = r.byte()
        require(2 <= bits <= 8 and palette > 0, "invalid GIF image data")
        _gif_lzw(r.image_data(), bits, width * height, palette)
        delays.append(pending)
        pending = None
        transparent_index = None
        require(sum(delays) <= MAX_CYCLE_MS, "GIF cycle limit")
    raise Reject("missing GIF trailer")


def _verify_actual(source: bytes, mime: str) -> Actual:
    fmt = "PNG" if mime == PNG else "GIF"
    actual = _png_preflight(source) if mime == PNG else _gif_preflight(source)
    try:
        with Image.open(io.BytesIO(source), formats=[fmt]) as im:
            require(im.format == fmt and im.size == (actual.width, actual.height), "canvas mismatch")
            require(im.n_frames == (len(actual.frame_delays_ms) or 1), "frame count mismatch")
            for i in range(im.n_frames):
                im.seek(i)
                require(im.size == (actual.width, actual.height), "frame canvas mismatch")
                if actual.frame_delays_ms:
                    require(im.info.get("duration") == actual.frame_delays_ms[i], "frame timing mismatch")
                mask = im.convert("RGBA").getchannel("A")
                alpha_min, alpha_max = mask.getextrema()
                require(alpha_min == 0 and alpha_max > 0, "visible subject and fully transparent background required")
    except (OSError, SyntaxError, struct.error, ValueError, Image.DecompressionBombError) as exc:
        if isinstance(exc, Reject):
            raise
        raise Reject("media decode rejected") from exc
    return actual


def publish_expert_media(
    principal: Principal,
    review: MediaReview,
    store: ExpertStore,
    *,
    authorize_source: Authorizer | None = None,
) -> None:
    """Offline contract; actual server identity, provenance, and transaction adapters are not implemented."""
    require(callable(authorize_source), "trusted source authorizer required")
    require(principal.email_verified is True and isinstance(principal.uid, str)
            and bool(UID.fullmatch(principal.uid)) and principal.uid not in (".", ".."), "verified owner required")
    require(review.design_id in {principal.uid + "_" + str(i) for i in range(1, 11)}, "draft does not belong to owner")
    require(isinstance(review.revision, str) and 0 < len(review.revision) <= 128
            and isinstance(review.receipt, str) and 0 < len(review.receipt) <= 512, "invalid review data")
    require(isinstance(review.mime, str) and review.mime in MIMES
            and type(review.payload) is bytes and 0 < len(review.payload) <= MAX_BYTES, "media limit")
    require(type(review.canvas_width) is type(review.canvas_height) is type(review.frame_count) is
            type(review.cycle_ms) is int and _hotspot(review.hotspot_x) and _hotspot(review.hotspot_y),
            "invalid submitted media metadata")
    require(isinstance(review.sha256, str) and bool(SHA256.fullmatch(review.sha256)), "invalid media digest")
    digest = hashlib.sha256(review.payload).hexdigest()
    require(hmac.compare_digest(digest, review.sha256), "media digest mismatch")
    require(authorize_source(principal, review.design_id, review.revision, digest, review.receipt) is True,
            "trusted Expert source was not verified")
    actual = _verify_actual(review.payload, review.mime)
    require((review.canvas_width, review.canvas_height) == (actual.width, actual.height)
            and review.frame_count == (len(actual.frame_delays_ms) or 1)
            and review.cycle_ms == sum(actual.frame_delays_ms), "reviewed metadata differs from decoded media")
    require(0 <= math.floor(review.hotspot_x * actual.width) < actual.width
            and 0 <= math.floor(review.hotspot_y * actual.height) < actual.height, "hotspot outside canvas")

    def transaction(tx: ExpertTransaction) -> None:
        gate = tx.read_gate(principal.uid, review.design_id)
        r = gate.reservation
        require(all(value is True for value in (gate.media_enabled, gate.community_enabled,
                                                gate.community_writes_enabled, gate.actor_is_pilot))
                and gate.cleanup_hold_active is False, "pilot does not permit publication")
        require(r.owner_uid == principal.uid and r.design_id == review.design_id and r.revision == review.revision
                and r.sha256 == digest and r.explicitly_confirmed is True and r.vector_only_draft is True
                and r.already_has_expert_media is False and _hotspot(r.hotspot_x) and _hotspot(r.hotspot_y)
                and r.hotspot_x == review.hotspot_x and r.hotspot_y == review.hotspot_y,
                "review reservation is no longer valid")
        tx.commit_validated_publication(r, {
            "schema": 1,
            "mime": review.mime,
            "payload": review.payload,
            "canvasWidth": actual.width,
            "canvasHeight": actual.height,
            "hotspotX": review.hotspot_x,
            "hotspotY": review.hotspot_y,
            "frameCount": review.frame_count,
            "cycleMs": review.cycle_ms,
            "sha256": digest,
            "validatedAt": tx.server_timestamp(),
        })

    store.transaction(transaction)
