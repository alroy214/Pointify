package com.alroy.pointify.sandbox;

import android.os.IBinder;
import android.content.res.AssetFileDescriptor;
import android.content.res.Resources;
import android.util.TypedValue;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Emulator-only experiment. Not an application component or user-facing root action. */
public final class EmulatorFrroTrial {
    private static final String OWNER = "com.android.shell";
    private static final String NAME = "PointifyLabHandVisual";
    private static final String CONTROL_NAME = "PointifyLabAssetControl";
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
        System.out.println("CASE=" + (scalar ? "scalar-registration-only" : "framework-hand-asset"));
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
            try (AssetFileDescriptor fd = scalar ? null : frameworkHandAsset()) {
                System.out.println("PHASE: constructing fabricated overlay");
                Object ob = builder.getConstructor(String.class, String.class, String.class)
                    .newInstance(OWNER, name, TARGET);
                if (scalar) {
                    builder.getMethod("setResourceValue", String.class, int.class, int.class)
                        .invoke(ob, resource, android.util.TypedValue.TYPE_INT_COLOR_ARGB8, 0xff010101);
                } else {
                    int handId = Resources.getSystem().getIdentifier("pointer_hand", "drawable", TARGET);
                    // D2a: supported Builder call, no transaction or mutation if rejected.
                    Object referenceBuilder = builder.getConstructor(String.class, String.class, String.class)
                        .newInstance(OWNER, "PointifyLabReferenceProbe", TARGET);
                    try {
                        builder.getMethod("setResourceValue", String.class, int.class, int.class)
                            .invoke(referenceBuilder, RESOURCE, TypedValue.TYPE_REFERENCE, handId);
                        System.out.println("REFERENCE_BUILDER_ACCEPTED=true");
                        // This is only a construction probe. Do not register a second overlay.
                    } catch (InvocationTargetException error) {
                        if (!(error.getCause() instanceof IllegalArgumentException)) throw error;
                        System.out.println("REFERENCE_BUILDER_REJECTED=" + error.getCause());
                    }
                    // D2b: documented asset descriptor API; existing framework APK, read-only.
                    System.out.println("ASSET_OFFSET=" + fd.getStartOffset() + " ASSET_LENGTH=" + fd.getLength());
                    if (fd.getLength() <= 0 || fd.getStartOffset() < 0) {
                        throw new IllegalStateException("Invalid asset extent");
                    }
                    builder.getMethod("setResourceValue", String.class, AssetFileDescriptor.class, String.class)
                        .invoke(ob, RESOURCE, fd, "mdpi");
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
                // Keep overlay active for host-side mouse and screenshot observations.
                // No cache hook, configuration change, process restart, or input service call.
                System.out.println("VISUAL_WINDOW_OPEN=true");
                System.out.flush();
                Thread.sleep(45000);
                System.out.println("VISUAL_WINDOW_CLOSED=true");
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

    private static AssetFileDescriptor frameworkHandAsset() throws Exception {
        Resources resources = Resources.getSystem();
        int id = resources.getIdentifier("pointer_hand", "drawable", TARGET);
        if (id == 0) throw new IllegalStateException("Framework hand bitmap unavailable");
        TypedValue value = new TypedValue();
        resources.getValue(id, value, true);
        System.out.println("HAND_ASSET=" + value.string);
        if (value.string == null || !value.string.toString().endsWith(".png")) {
            throw new IllegalStateException("Expected an existing PNG hand resource");
        }
        AssetFileDescriptor descriptor = resources.openRawResourceFd(id);
        if (descriptor == null) throw new IllegalStateException("Framework hand asset compressed or inaccessible");
        System.out.println("FRAMEWORK_ASSET_FD_READY=true");
        return descriptor;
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
