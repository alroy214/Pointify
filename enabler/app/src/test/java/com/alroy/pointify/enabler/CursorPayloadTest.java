package com.alroy.pointify.enabler;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public final class CursorPayloadTest {
    @Test public void roundTripPreservesArgbAndFractionalHotspot() {
        int[] pixels = {0, 0xffabcdef, 0x80112233, 0xffffffff};
        CursorPayload input = new CursorPayload(2, 2, .5f, 1.25f, pixels);
        pixels[0] = -1;
        CursorPayload output = CursorPayload.decode(input.encode());
        assertEquals(2, output.width);
        assertEquals(2, output.height);
        assertEquals(.5f, output.hotspotX, 0f);
        assertEquals(1.25f, output.hotspotY, 0f);
        assertArrayEquals(new int[]{0, 0xffabcdef, 0x80112233, 0xffffffff}, output.pixels());
        int[] copy = output.pixels();
        copy[0] = -1;
        assertEquals(0, output.pixels()[0]);
    }

    @Test public void maxSizeMatchesPointifyRendererLimit() {
        CursorPayload max = new CursorPayload(384, 384, 383f, 383f, new int[384 * 384]);
        assertEquals(CursorPayload.MAX_BYTES, max.encode().length);
        assertEquals(384, CursorPayload.decode(max.encode()).width);
    }

    @Test public void rejectsMalformedGeometryAndLength() {
        assertThrows(IllegalArgumentException.class, () -> new CursorPayload(385, 1, 0, 0, new int[385]));
        assertThrows(IllegalArgumentException.class, () -> new CursorPayload(1, 1, Float.NaN, 0, new int[1]));
        assertThrows(IllegalArgumentException.class, () -> new CursorPayload(1, 1, 0, 1, new int[1]));
        assertThrows(IllegalArgumentException.class, () -> new CursorPayload(1, 1, -1, 0, new int[1]));
        assertThrows(IllegalArgumentException.class, () -> new CursorPayload(1, 1, 0, 0, new int[2]));
        byte[] valid = new CursorPayload(1, 1, 0, 0, new int[1]).encode();
        assertThrows(IllegalArgumentException.class, () -> CursorPayload.decode(Arrays.copyOf(valid, valid.length - 1)));
        assertThrows(IllegalArgumentException.class, () -> CursorPayload.decode(Arrays.copyOf(valid, valid.length + 1)));
        byte[] badMagic = valid.clone();
        badMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> CursorPayload.decode(badMagic));
        byte[] huge = valid.clone();
        ByteBuffer.wrap(huge).putInt(4, Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> CursorPayload.decode(huge));
    }
}
