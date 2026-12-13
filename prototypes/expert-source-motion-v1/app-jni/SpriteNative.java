package com.alroy.pointify.designer;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import javax.imageio.ImageIO;

/** Host JNI replay for the exact Android bridge symbol. Not an app source file. */
public class SpriteNative {
    public native byte[] flameMotion(byte[] source, String subject, int x, int y);

    public static void main(String[] args) throws Exception {
        System.load(Path.of(args[0]).toAbsolutePath().toString());
        var fixture = Files.readAllLines(Path.of(args[1]));
        var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(fixture.get(1))));
        final int side = 18;
        byte[] rgba = new byte[side * side * 4];
        for (int i = 0; i < side * side; i++) {
            int argb = image.getRGB(i % side, i / side);
            int p = i * 4;
            rgba[p] = (byte) (argb >>> 16);
            rgba[p + 1] = (byte) (argb >>> 8);
            rgba[p + 2] = (byte) argb;
            rgba[p + 3] = (byte) (argb >>> 24);
        }
        var runtime = new SpriteNative();
        var packet = runtime.flameMotion(rgba, "fire", 9, 9);
        if (!Arrays.equals(packet, Base64.getDecoder().decode(fixture.get(3)))) {
            throw new AssertionError("Native bridge changed the genuine timeline bytes");
        }
        for (String label : new String[]{"red fire", "FIRE", "éire", "火", "blue fire", "fire "}) {
            if (runtime.flameMotion(rgba, label, 9, 9) != null) throw new AssertionError(label);
        }
        if (runtime.flameMotion(rgba, "flame", 9, 9) == null ||
            runtime.flameMotion(rgba, "fire", 0, 9) != null) {
            throw new AssertionError("Flame label or hotspot binding differs from kernel");
        }
        System.out.println("JNI packet matches all real model frame and timing bytes");
    }
}

