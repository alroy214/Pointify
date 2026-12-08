package com.alroy.pointify.sandbox;

import android.os.IBinder;
import android.content.res.AssetFileDescriptor;
import android.content.res.Resources;
import android.content.res.AssetManager;
import android.util.TypedValue;
import java.lang.reflect.Method;

/** Emulator-only experiment. Not an application component or user-facing root action. */
public final class EmulatorFrroTrial {
    private static final String OWNER = "com.android.shell";
    private static final String NAME = "PointifyLabD78Asset";
    private static final String CONTROL_NAME = "PointifyLabInstalledControl";
    private static final String TARGET = "android";
    private static final String RESOURCE = "android:drawable/pointer_arrow_vector";
    private EmulatorFrroTrial() {}

    public static void main(String[] args) {
        try {
            if (args.length != 3 || !args[0].matches("/data/app/[a-zA-Z0-9_./=~+-]+/base\\.apk")) {
                throw new IllegalArgumentException("Expected installed lab APK path");
            }
            String design = args[1];
            if ("probe".equals(design)) { probeVector(); return; }
            if (!"control".equals(design) && !"ring".equals(design) && !"cross".equals(design)) {
                throw new IllegalArgumentException("Unknown design");
            }
            String config = args[2];
            if (!"mdpi".equals(config) && !"default".equals(config) && !"anydpi".equals(config)) {
                throw new IllegalArgumentException("Unsupported resource configuration");
            }
            trial("control".equals(design), args[0], design, config);
        } catch (Throwable failure) {
            System.out.println("TRIAL_FAILURE:");
            failure.printStackTrace(System.out);
            System.exit(1);
        }
    }

    private static void trial(boolean scalar, String apk, String design, String config) throws Exception {
        if (android.os.Build.VERSION.SDK_INT != 36 || android.os.Process.myUid() != 0 || !"1".equals(prop("ro.kernel.qemu"))
                || !("userdebug".equals(prop("ro.build.type")) || "eng".equals(prop("ro.build.type")))) {
            throw new SecurityException("Disposable rooted emulator only");
        }
        if (!"0".equals(command("/system/bin/am", "get-current-user").trim())) {
            throw new IllegalStateException("Only user 0 supported");
        }

        String name = scalar ? CONTROL_NAME : NAME + design + config;
        String resource = scalar ? "android:color/black" : RESOURCE;
        System.out.println("CASE=" + (scalar ? "scalar-registration-only" : "installed-apk-" + design));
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
            try (AssetManager assets = scalar ? null : installedAssets(apk);
                 AssetFileDescriptor fd = scalar ? null : assets.openFd("frro/" + design + ".png")) {
                System.out.println("PHASE: constructing fabricated overlay");
                Object ob = builder.getConstructor(String.class, String.class, String.class)
                    .newInstance(OWNER, name, TARGET);
                if (scalar) {
                    builder.getMethod("setResourceValue", String.class, int.class, int.class)
                        .invoke(ob, resource, android.util.TypedValue.TYPE_INT_COLOR_ARGB8, 0xff010101);
                } else {
                    System.out.println("INSTALLED_ASSET_READY=" + design);
                    System.out.println("ASSET_OFFSET=" + fd.getStartOffset() + " ASSET_LENGTH=" + fd.getLength());
                    if (fd.getLength() <= 0 || fd.getStartOffset() < 0) {
                        throw new IllegalStateException("Invalid asset extent");
                    }
                    builder.getMethod("setResourceValue", String.class, AssetFileDescriptor.class, String.class)
                        .invoke(ob, resource, fd, "default".equals(config) ? null : config);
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
                System.out.println("CONFIGURATION=" + config);
                System.out.println("VISUAL_WINDOW_OPEN=" + design);
                System.out.flush();
                Thread.sleep(65000);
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

    private static void probeVector() throws Exception {
        if (android.os.Build.VERSION.SDK_INT != 36 || android.os.Process.myUid() != 0
                || !"1".equals(prop("ro.kernel.qemu")) || !"userdebug".equals(prop("ro.build.type"))) {
            throw new SecurityException("Disposable rooted emulator only");
        }
        Class<?> flags = Class.forName("android.view.flags.Flags");
        boolean vector = (Boolean) flags.getMethod("enableVectorCursors").invoke(null);
        System.out.println("VECTOR_CURSORS=" + vector);
        System.out.println("VECTOR_A11Y=" + flags.getMethod("enableVectorCursorA11ySettings").invoke(null));
        try {
            Class<?> resourceFlags = Class.forName("android.content.res.Flags");
            System.out.println("SYSTEM_CONTEXT_APPINFO_FLAG=" + resourceFlags.getMethod("systemContextHandleAppInfoChanged").invoke(null));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            System.out.println("SYSTEM_CONTEXT_APPINFO_FLAG=unavailable");
        }
        Resources res = Resources.getSystem();
        for (String name : new String[]{"pointer_arrow","pointer_arrow_icon","pointer_arrow_vector","pointer_arrow_vector_icon","pointer_arrow_large"}) {
            int id = res.getIdentifier(name,"drawable",TARGET);
            if (id == 0) { System.out.println("RESOURCE_ABSENT=" + name); continue; }
            TypedValue value = new TypedValue();
            res.getValue(id,value,true);
            System.out.println("RESOURCE=" + name + " -> " + value.string);
        }
        if (!vector || res.getIdentifier("pointer_arrow_vector","drawable",TARGET) == 0) {
            throw new IllegalStateException("Vector hypothesis not applicable; no overlay or setting mutation");
        }
    }

    private static AssetManager installedAssets(String apk) throws Exception {
        AssetManager manager = AssetManager.class.getDeclaredConstructor().newInstance();
        try {
            Method add = AssetManager.class.getMethod("addAssetPath", String.class);
            int cookie = (Integer) add.invoke(manager, apk);
            if (cookie == 0) throw new IllegalStateException("Could not open installed APK");
            return manager;
        } catch (Exception failure) {
            manager.close();
            throw failure;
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
