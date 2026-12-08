package com.alroy.pointify.enabler;

import android.graphics.Bitmap;
import android.view.PointerIcon;
import java.lang.reflect.Field;

/** Adapter inside the module only; called after successful backend/identity checks. */
final class CursorIconCodec {
    private final Field type = field("mType");
    private final int customType = readCustomType();
    private final Field bitmap = field("mBitmap");
    private final Field x = field("mHotSpotX");
    private final Field y = field("mHotSpotY");

    CursorPayload capture(PointerIcon icon) throws ReflectiveOperationException {
        if (icon == null || type.getInt(icon) != customType) {
            throw new IllegalArgumentException("Only custom cursors accepted");
        }
        Bitmap image = (Bitmap) bitmap.get(icon);
        if (image == null || image.isRecycled() || image.getWidth() < 1 || image.getHeight() < 1
                || image.getWidth() > CursorPayload.MAX_DIMENSION
                || image.getHeight() > CursorPayload.MAX_DIMENSION) {
            throw new IllegalArgumentException("Invalid bitmap");
        }
        int width = image.getWidth(), height = image.getHeight();
        int[] pixels = new int[width * height];
        image.getPixels(pixels, 0, width, 0, 0, width, height);
        return new CursorPayload(width, height, x.getFloat(icon), y.getFloat(icon), pixels);
    }

    PointerIcon materialize(CursorPayload payload) {
        Bitmap image = Bitmap.createBitmap(payload.pixels(), payload.width, payload.height,
                Bitmap.Config.ARGB_8888);
        return PointerIcon.create(image, payload.hotspotX, payload.hotspotY);
    }

    private static int readCustomType() {
        try {
            return field("TYPE_CUSTOM").getInt(null);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Custom cursor type unavailable", error);
        }
    }

    private static Field field(String name) {
        try {
            Field field = PointerIcon.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Unsupported PointerIcon layout", error);
        }
    }
}
