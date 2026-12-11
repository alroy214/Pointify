package com.alroy.pointify.designer;

/** Recipe V2 seed expansion. Only unsigned 32-bit arithmetic before the exact binary division. */
public final class RecipeNoise {
    private RecipeNoise() {}

    public static float[] sample(long seed) {
        if ((seed >>> 32) != 0) throw new IllegalArgumentException("Expected a 32-bit seed");
        int state = (int) seed;
        float[] noise = new float[1024];
        for (int i = 0; i < noise.length; i++) {
            int sum = 0;
            for (int j = 0; j < 12; j++) {
                state = state * 747796405 + (int) 2891336453L;
                int word = ((state >>> ((state >>> 28) + 4)) ^ state) * 277803737;
                sum += (word ^ (word >>> 22)) >>> 16;
            }
            noise[i] = (sum - 393210) / 65536.0f;
        }
        return noise;
    }
}
