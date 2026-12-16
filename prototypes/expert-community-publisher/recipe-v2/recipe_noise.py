"""Recipe V2 seed expansion shared with Android's RecipeNoise.java."""

_MASK = (1 << 32) - 1


def sample(seed: int) -> list[float]:
    if type(seed) is not int or not 0 <= seed <= _MASK:
        raise ValueError("expected a 32-bit seed")
    state = seed
    values = []
    for _ in range(1024):
        total = 0
        for _ in range(12):
            state = (state * 747796405 + 2891336453) & _MASK
            word = (((state >> ((state >> 28) + 4)) ^ state) * 277803737) & _MASK
            total += (word ^ (word >> 22)) >> 16
        values.append((total - 393210) / 65536.0)
    return values
