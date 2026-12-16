"""Strict server-side decoder for the version-2 on-device recipe."""
from dataclasses import dataclass


@dataclass(frozen=True)
class Recipe:
    version: int
    model: int
    token_ids: tuple[int, ...]
    seed: int
    format: int
    motion: int
    hot_x: int
    hot_y: int


_KEYS = frozenset(("version", "model", "tokenIds", "seed", "format", "motion", "hotX", "hotY"))


def _integer(value: object, lo: int, hi: int) -> int:
    if type(value) is not int or not lo <= value <= hi:
        raise ValueError("invalid recipe integer")
    return value


def validate_recipe(raw: object) -> Recipe:
    """Reject unknown fields and types; return only immutable bounded model inputs."""
    if type(raw) is not dict or raw.keys() != _KEYS:
        raise ValueError("invalid recipe fields")
    tokens = raw["tokenIds"]
    if type(tokens) is not list or len(tokens) != 12:
        raise ValueError("invalid token sequence length")
    parsed = []
    padding = False
    for token in tokens:
        token = _integer(token, 0, 10946)
        if token == 0:
            padding = True
        elif padding or token < 3:
            raise ValueError("invalid token sequence")
        else:
            parsed.append(token)
    if not parsed:
        raise ValueError("recipe has no tokens")

    output_format = _integer(raw["format"], 0, 1)
    motion = _integer(raw["motion"], 0, 1)
    if output_format != motion:
        raise ValueError("invalid format and motion combination")
    return Recipe(_integer(raw["version"], 2, 2), _integer(raw["model"], 1, 1),
                  tuple(parsed), _integer(raw["seed"], 0, 4294967295),
                  output_format, motion, _integer(raw["hotX"], 0, 17),
                  _integer(raw["hotY"], 0, 17))
