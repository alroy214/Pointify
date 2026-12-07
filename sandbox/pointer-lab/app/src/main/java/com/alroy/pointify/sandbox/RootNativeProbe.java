package com.alroy.pointify.sandbox;

import android.os.IBinder;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.TreeSet;

/** Entry point for a short-lived root app_process. Never calls pointer setters. */
public final class RootNativeProbe {
    private RootNativeProbe() {}

    public static void main(String[] args) {
        int uid = android.os.Process.myUid();
        System.out.println("Root helper UID=" + uid + " SDK=" + android.os.Build.VERSION.SDK_INT);
        if (uid != 0) {
            System.out.println("ABORT: root not confirmed");
            return;
        }
        for (String name : new String[] {"android.view.PointerIcon",
                "android.hardware.input.InputManager",
                "android.hardware.input.InputManagerGlobal",
                "android.hardware.input.IInputManager",
                "android.hardware.input.IInputManager$Stub",
                "android.hardware.input.IInputManager$Stub$Proxy"}) {
            inspect(name);
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getMethod("getService", String.class);
            IBinder binder = (IBinder) get.invoke(null, "input");
            System.out.println("input binder: " + (binder == null ? "unavailable"
                : binder.getInterfaceDescriptor() + " | alive=" + binder.isBinderAlive()));
        } catch (Exception | LinkageError e) {
            System.out.println("input binder query failed: " + e);
        }
        inspectResources();
        inspectOverlay();
        System.out.println("END: read-only; no pointer setter or overlay transaction invoked");
    }

    private static void inspectResources() {
        System.out.println("=== Cursor feature flags ===");
        for (String name : new String[] {"enableVectorCursors", "enableVectorCursorA11ySettings"}) {
            try {
                Class<?> flags = Class.forName("android.view.flags.Flags");
                System.out.println(name + "=" + flags.getMethod(name).invoke(null));
            } catch (Exception | LinkageError e) {
                System.out.println(name + ": unavailable (" + e.getClass().getSimpleName() + ")");
            }
        }
        System.out.println("=== Framework cursor resource candidates (system resources) ===");
        try {
            android.content.res.Resources resources = android.content.res.Resources.getSystem();
            for (String name : new String[] {"pointer_arrow", "pointer_arrow_icon",
                    "pointer_arrow_vector", "pointer_arrow_vector_icon",
                    "pointer_hand", "pointer_hand_icon", "pointer_hand_vector",
                    "pointer_hand_vector_icon"}) {
                int id = resources.getIdentifier(name, "drawable", "android");
                if (id == 0) {
                    System.out.println(name + ": absent");
                    continue;
                }
                android.util.TypedValue value = new android.util.TypedValue();
                resources.getValue(id, value, true);
                System.out.println(name + ": 0x" + Integer.toHexString(id) + " -> " + value.string);
            }
        } catch (Exception | LinkageError e) {
            System.out.println("Resource lookup failed: " + e);
        }
        System.out.println("System resources are not a readback of the rendered cursor.");
    }

    private static void inspectOverlay() {
        System.out.println("=== Overlay manager / rollback API discovery ===");
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "overlay");
            System.out.println("overlay binder: " + (binder == null ? "unavailable"
                : binder.getInterfaceDescriptor() + " | alive=" + binder.isBinderAlive()));
        } catch (Exception | LinkageError e) {
            System.out.println("overlay binder query failed: " + e);
        }
        for (String className : new String[] {"android.content.om.IOverlayManager",
                "android.content.om.OverlayManagerTransaction$Builder",
                "android.content.om.FabricatedOverlay",
                "android.content.om.FabricatedOverlay$Builder"}) {
            try {
                Class<?> cls = Class.forName(className);
                TreeSet<String> matches = new TreeSet<>();
                for (Method method : cls.getDeclaredMethods()) {
                    String name = method.getName().toLowerCase(Locale.ROOT);
                    if (name.contains("overlay") || name.contains("resource")
                            || name.equals("commit") || name.equals("setenabled")) {
                        matches.add(method.toString());
                    }
                }
                System.out.println(className + ": " + matches.size() + " visible methods");
                for (String match : matches) System.out.println("  " + match);
            } catch (Exception | LinkageError e) {
                System.out.println(className + ": " + e);
            }
        }
    }

    private static void inspect(String name) {
        try {
            TreeSet<String> matches = new TreeSet<>();
            for (Method m : Class.forName(name).getDeclaredMethods()) {
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (n.contains("pointer") || n.contains("cursor")) {
                    matches.add(m.toString());
                }
            }
            System.out.println(name + ": " + matches.size() + " visible methods");
            for (String match : matches) System.out.println("  " + match);
        } catch (Exception | LinkageError e) {
            System.out.println(name + ": " + e);
        }
    }
}
