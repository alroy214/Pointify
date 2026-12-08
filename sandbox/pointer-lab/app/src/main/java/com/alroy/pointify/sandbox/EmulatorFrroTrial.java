package com.alroy.pointify.sandbox;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import java.lang.reflect.Method;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

/** Emulator-only experiment. Not an application component or user-facing root action. */
public final class EmulatorFrroTrial {
    private static final String OWNER = "com.android.shell";
    private static final String NAME = "PointifyLabMemoryCursor";
    private static final String CONTROL_NAME = "PointifyLabMemoryControl";
    private static final String TARGET = "android";
    private static final String RESOURCE = "android:drawable/pointer_arrow";
    private EmulatorFrroTrial() {}

    public static void main(String[] args) {
        try {
            trial(true);
            trial(false);
        } catch (Throwable failure) {
            System.out.println("TRIAL_FAILURE:");
            failure.printStackTrace(System.out);
            System.exit(1);
        }
    }

    private static void trial(boolean scalar) throws Exception {
        if (android.os.Build.VERSION.SDK_INT != 36 || android.os.Process.myUid() != 0 || !"1".equals(prop("ro.kernel.qemu"))
                || !("userdebug".equals(prop("ro.build.type")) || "eng".equals(prop("ro.build.type")))) {
            throw new SecurityException("Disposable rooted emulator only");
        }
        if (!"0".equals(command("/system/bin/am", "get-current-user").trim())) {
            throw new IllegalStateException("Only user 0 supported");
        }

        String name = scalar ? CONTROL_NAME : NAME;
        String resource = scalar ? "android:color/black" : RESOURCE;
        System.out.println("CASE=" + (scalar ? "scalar-registration-only" : "binary-cursor-memfd"));
        System.out.println("idmap2d before: " + prop("init.svc.idmap2d"));
        Class<?> service = Class.forName("android.content.om.IOverlayManager");
        Class<?> identifier = Class.forName("android.content.om.OverlayIdentifier");
        Class<?> overlay = Class.forName("android.content.om.FabricatedOverlay");
        Class<?> builder = Class.forName("android.content.om.FabricatedOverlay$Builder");
        Class<?> txn = Class.forName("android.content.om.OverlayManagerTransaction");
        Class<?> txBuilder = Class.forName("android.content.om.OverlayManagerTransaction$Builder");
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
            .getMethod("getService", String.class).invoke(null, "overlay");
        Object manager = Class.forName("android.content.om.IOverlayManager$Stub")
            .getMethod("asInterface", IBinder.class).invoke(null, binder);
        Object id = identifier.getConstructor(String.class, String.class).newInstance(OWNER, name);
        Method info = service.getMethod("getOverlayInfoByIdentifier", identifier, int.class);
        Method commit = service.getMethod("commit", txn);
        Method build = txBuilder.getMethod("build");
        Method unregister = txBuilder.getMethod("unregisterFabricatedOverlay", identifier);
        Method enable = txBuilder.getMethod("setEnabled", identifier, boolean.class, int.class);
        Method register = txBuilder.getMethod("registerFabricatedOverlay", overlay);

        if (info.invoke(manager, id, 0) != null) {
            throw new IllegalStateException("Existing test overlay; discard emulator");
        }
        String baseline = lookup(resource);
        System.out.println("BASELINE: " + baseline);
        boolean attempted = false;
        boolean removed = false;
        try {
            byte[] png = scalar ? null : createPng();
            try (ParcelFileDescriptor fd = scalar ? null : memoryDescriptor(png)) {
                System.out.println("PHASE: constructing fabricated overlay");
                Object ob = builder.getConstructor(String.class, String.class, String.class)
                    .newInstance(OWNER, name, TARGET);
                if (scalar) {
                    builder.getMethod("setResourceValue", String.class, int.class, int.class)
                        .invoke(ob, resource, android.util.TypedValue.TYPE_INT_COLOR_ARGB8, 0xff010101);
                } else {
                    System.out.println("FD_SIZE=" + fd.getStatSize() + " PNG_SIZE=" + png.length);
                    if (fd.getStatSize() <= 0 || fd.getStatSize() != png.length) {
                        throw new IllegalStateException("Invalid binary descriptor size");
                    }
                    builder.getMethod("setResourceValue", String.class, ParcelFileDescriptor.class, String.class)
                        .invoke(ob, resource, fd, "mdpi");
                }
                Object fabricated = builder.getMethod("build").invoke(ob);
                Object registration = txBuilder.getConstructor().newInstance();
                register.invoke(registration, fabricated);
                System.out.println("PHASE: committing registration");
                attempted = true;
                commit.invoke(manager, build.invoke(registration));
                Object registered = info.invoke(manager, id, 0);
                System.out.println("REGISTERED: " + registered);
                if (registered == null) throw new IllegalStateException("Registration not observable");
                if (scalar) {
                    if ((Boolean) registered.getClass().getMethod("isEnabled").invoke(registered)) {
                        throw new IllegalStateException("Unexpectedly enabled scalar control");
                    }
                    System.out.println("SCALAR_REGISTERED=true");
                    return;
                }
                Object activation = txBuilder.getConstructor().newInstance();
                enable.invoke(activation, id, true, 0);
                System.out.println("PHASE: committing enable");
                commit.invoke(manager, build.invoke(activation));
                Object active = info.invoke(manager, id, 0);
                System.out.println("ACTIVE: " + active);
                boolean isEnabled = active != null && (Boolean) active.getClass().getMethod("isEnabled").invoke(active);
                System.out.println("ENABLED=" + isEnabled);
                String changed = lookup(resource);
                System.out.println("LOOKUP DURING: " + changed);
                System.out.println("LOOKUP_CHANGED=" + !baseline.equals(changed));
                if (!isEnabled) throw new IllegalStateException("Overlay did not enable; policy or idmap failure");
                if (baseline.equals(changed)) throw new IllegalStateException("Enabled but resource lookup unchanged");
            }
        } finally {
            try {
                if (attempted) {
                    Object cleanup = txBuilder.getConstructor().newInstance();
                    unregister.invoke(cleanup, id);
                    commit.invoke(manager, build.invoke(cleanup));
                    removed = info.invoke(manager, id, 0) == null;
                } else {
                    removed = info.invoke(manager, id, 0) == null;
                }
            } finally {
                
                String after = lookup(resource);
                System.out.println("LOOKUP AFTER: " + after);
                System.out.println("REMOVED=" + removed);
                System.out.println("BASELINE_RESTORED=" + baseline.equals(after));
                System.out.println("idmap2d after: " + prop("init.svc.idmap2d"));
                if (!removed || !baseline.equals(after)) {
                    throw new IllegalStateException("Rollback unverified; discard emulator");
                }
            }
        }
    }

    private static byte[] createPng() throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        try {
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(0xffff00b4);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(10);
            new Canvas(bitmap).drawCircle(48, 48, 36, paint);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IllegalStateException("PNG encoding failed");
            }
            return out.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }

    private static ParcelFileDescriptor memoryDescriptor(byte[] png) throws Exception {
        // Reflection accommodates SDK stubs that omit the syscall wrapper.
        Method create = Os.class.getMethod("memfd_create", String.class, int.class);
        int cloexec = OsConstants.class.getField("MFD_CLOEXEC").getInt(null);
        FileDescriptor raw = (FileDescriptor) create.invoke(null, "pointify-frro-lab", cloexec);
        try {
            int offset = 0;
            while (offset < png.length) {
                int count = Os.write(raw, png, offset, png.length - offset);
                if (count <= 0) throw new IllegalStateException("Short memfd write");
                offset += count;
            }
            if (Os.fstat(raw).st_size != png.length ||
                    Os.lseek(raw, 0, OsConstants.SEEK_SET) != 0) {
                throw new IllegalStateException("Unexpected memfd length or position");
            }
            System.out.println("MEMFD_READY=true");
            return ParcelFileDescriptor.dup(raw);
        } finally {
            Os.close(raw);
        }
    }

    private static String prop(String name) throws Exception {
        return command("/system/bin/getprop", name).trim();
    }

    private static String lookup(String resource) throws Exception {
        return command("/system/bin/cmd", "overlay", "lookup", "--user", "0", TARGET, resource).trim();
    }

    private static String command(String... arguments) throws Exception {
        Process process = new ProcessBuilder(arguments).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new IllegalStateException("Read-only command timed out");
            }
            byte[] bytes = new byte[8192];
            int length = process.getInputStream().read(bytes);
            String output = new String(bytes, 0, Math.max(0, length), java.nio.charset.StandardCharsets.UTF_8);
            if (process.exitValue() != 0) throw new IllegalStateException(output);
            return output;
        } finally {
            process.destroyForcibly();
        }
    }
}
