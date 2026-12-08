package com.alroy.pointify.enabler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Internal, versioned bounded wire format. No Java serialization or arbitrary file paths. */
final class CursorPayload {
    static final int MAX_DIMENSION = 384;
    private static final int MAGIC = 0x50544331; // PTC1
    private static final int HEADER = 24;
    static final int MAX_BYTES = HEADER + MAX_DIMENSION * MAX_DIMENSION * 4;
    final int width;
    final int height;
    final float hotspotX;
    final float hotspotY;
    private final int[] pixels;

    CursorPayload(int width, int height, float hotspotX, float hotspotY, int[] pixels) {
        validateGeometry(width, height, hotspotX, hotspotY);
        if (pixels == null || pixels.length != width * height) {
            throw new IllegalArgumentException("Invalid pixel count");
        }
        this.width = width;
        this.height = height;
        this.hotspotX = hotspotX;
        this.hotspotY = hotspotY;
        this.pixels = pixels.clone();
    }

    int[] pixels() { return pixels.clone(); }

    byte[] encode() {
        ByteBuffer out = ByteBuffer.allocate(HEADER + pixels.length * 4).order(ByteOrder.BIG_ENDIAN);
        out.putInt(MAGIC).putInt(width).putInt(height).putFloat(hotspotX).putFloat(hotspotY)
                .putInt(pixels.length);
        for (int pixel : pixels) out.putInt(pixel);
        return out.array();
    }

    static CursorPayload decode(byte[] bytes) {
        if (bytes == null || bytes.length < HEADER || bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("Invalid payload size");
        }
        ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        if (in.getInt() != MAGIC) throw new IllegalArgumentException("Unknown format");
        int width = in.getInt(), height = in.getInt();
        float x = in.getFloat(), y = in.getFloat();
        validateGeometry(width, height, x, y);
        int count = in.getInt();
        if (count != width * height || in.remaining() != count * 4) {
            throw new IllegalArgumentException("Invalid pixel count or trailing data");
        }
        int[] pixels = new int[count];
        for (int i = 0; i < count; i++) pixels[i] = in.getInt();
        return new CursorPayload(width, height, x, y, pixels);
    }

    private static void validateGeometry(int w, int h, float x, float y) {
        if (w < 1 || h < 1 || w > MAX_DIMENSION || h > MAX_DIMENSION
                || !Float.isFinite(x) || !Float.isFinite(y)
                || x < 0 || y < 0 || x >= w || y >= h) {
            throw new IllegalArgumentException("Invalid cursor geometry");
        }
    }
}
