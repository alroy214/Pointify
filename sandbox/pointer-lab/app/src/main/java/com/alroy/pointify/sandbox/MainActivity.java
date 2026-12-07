package com.alroy.pointify.sandbox;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.view.PointerIcon;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import rikka.shizuku.Shizuku;

public final class MainActivity extends Activity {
    private static final int REQUEST_SHIZUKU = 27;
    private static final int LOG_LIMIT = 48000;
    private TextView log;
    private TextView control;
    private Button rootButton;
    private Button nativeButton;
    private final Shizuku.OnRequestPermissionResultListener permissionListener =
        (request, result) -> {
            if (request == REQUEST_SHIZUKU) runOnUiThread(() -> {
                append("Shizuku permission: " + (result == PackageManager.PERMISSION_GRANTED ? "granted" : "denied"));
                inspectShizuku(false);
            });
        };
    private final Shizuku.OnBinderReceivedListener receivedListener =
        () -> runOnUiThread(() -> inspectShizuku(false));
    private final Shizuku.OnBinderDeadListener deadListener =
        () -> runOnUiThread(() -> append("Shizuku disconnected"));

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        layout.setPadding(p, p, p, p);
        scroll.addView(layout);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        TextView title = new TextView(this);
        title.setText("Pointify Sandbox 0.3");
        title.setTextSize(24);
        layout.addView(title);
        TextView description = new TextView(this);
        description.setText("Research lab only. No system pointer writes. Root and Shizuku are optional; tests are read-only.");
        layout.addView(description);
        button(layout, "Diagnostics", v -> diagnostics());
        rootButton = button(layout, "Test direct root (su -c id -u)", v -> testRoot());
        nativeButton = button(layout, "Probe ROOT native APIs + resources", v -> probeNative());
        button(layout, "Inspect / authorize Shizuku", v -> inspectShizuku(true));
        button(layout, "Test LOCAL cursor", v -> localCursor());
        button(layout, "Restore LOCAL cursor", v -> {
            control.setPointerIcon(null);
            append("Local cursor reset; no system pointer was changed.");
        });
        control = new TextView(this);
        control.setText("Hover here with a mouse to see the test cursor.");
        control.setTextSize(18);
        control.setPadding(p, p * 2, p, p * 2);
        control.setBackgroundColor(0xff342a49);
        control.setTextColor(0xffffffff);
        layout.addView(control);
        button(layout, "Copy logs", v -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            clipboard.setPrimaryClip(ClipData.newPlainText("Pointify Sandbox", log.getText()));
        });
        button(layout, "Clear logs", v -> log.setText(""));
        log = new TextView(this);
        log.setTextIsSelectable(true);
        layout.addView(log);
        diagnostics();
        Shizuku.addRequestPermissionResultListener(permissionListener);
        Shizuku.addBinderDeadListener(deadListener);
        Shizuku.addBinderReceivedListenerSticky(receivedListener);
    }

    private Button button(LinearLayout layout, String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(listener);
        layout.addView(b);
        return b;
    }

    private void append(String line) {
        if (isDestroyed() || log == null) return;
        String value = log.getText().toString() + line + "\n";
        log.setText(value.length() > LOG_LIMIT ? value.substring(value.length() - LOG_LIMIT) : value);
    }

    private void diagnostics() {
        append("Device: " + Build.MANUFACTURER + " " + Build.MODEL +
            " | API " + Build.VERSION.SDK_INT + " | app UID " + android.os.Process.myUid());
        discover(PointerIcon.class);
        discover(android.hardware.input.InputManager.class);
        append("Reflection only: hidden APIs may be filtered; presence is not permission.");
    }

    private void discover(Class<?> type) {
        try {
            TreeSet<String> names = new TreeSet<>();
            for (Method method : type.getDeclaredMethods()) {
                String n = method.getName().toLowerCase(java.util.Locale.ROOT);
                if (n.contains("pointer") && (n.contains("set") || n.contains("display"))) {
                    names.add(method.toGenericString());
                }
            }
            append(type.getSimpleName() + ": " + (names.isEmpty() ? "no matching visible methods" : names));
        } catch (Exception | LinkageError e) {
            append(type.getSimpleName() + ": " + e.getClass().getSimpleName());
        }
    }

    private void testRoot() {
        rootButton.setEnabled(false);
        append("Root check requested; approve in your root manager if desired.");
        new Thread(() -> {
            java.lang.Process process = null;
            String result;
            try {
                process = new ProcessBuilder("su", "-c", "id -u")
                    .redirectErrorStream(true).start();
                if (!process.waitFor(20, TimeUnit.SECONDS)) {
                    result = "Root check timed out.";
                } else {
                    byte[] bytes = new byte[256];
                    int length = process.getInputStream().read(bytes);
                    String output = new String(bytes, 0, Math.max(0, length),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                    result = "Root exit=" + process.exitValue() + " output=" + output +
                        (process.exitValue() == 0 && output.equals("0") ? " (UID 0 confirmed)" : " (root not confirmed)");
                }
            } catch (Exception e) {
                result = "Root unavailable: " + e.getClass().getSimpleName();
            } finally {
                if (process != null) process.destroyForcibly();
            }
            final String message = result;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    append(message);
                    rootButton.setEnabled(true);
                }
            });
        }, "sandbox-root-probe").start();
    }

    private void probeNative() {
        final String apk = getApplicationInfo().sourceDir;
        if (apk == null || !apk.matches("/data/app/[A-Za-z0-9_./=~+-]+/base\\.apk")
                || apk.contains("/../") || apk.contains("/./")) {
            append("Refusing unexpected installed APK path.");
            return;
        }
        nativeButton.setEnabled(false);
        append("Starting read-only app_process probe via su.");
        new Thread(() -> {
            String command = "CLASSPATH='" + apk + "' exec /system/bin/app_process /system/bin "
                + "com.alroy.pointify.sandbox.RootNativeProbe";
            String result = RootCommand.run(command);
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    append(result);
                    nativeButton.setEnabled(true);
                }
            });
        }, "sandbox-native-probe").start();
    }

    private void inspectShizuku(boolean request) {
        if (isDestroyed()) return;
        try {
            if (!Shizuku.pingBinder()) {
                append("Shizuku/Sui not connected.");
                return;
            }
            if (Shizuku.isPreV11()) {
                append("Unsupported Shizuku version.");
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                append("Shizuku connected, permission not granted.");
                if (request && !Shizuku.shouldShowRequestPermissionRationale()) {
                    Shizuku.requestPermission(REQUEST_SHIZUKU);
                }
                return;
            }
            int uid = Shizuku.getUid();
            append("Shizuku API " + Shizuku.getVersion() + " UID " + uid +
                (uid == 0 ? " (root)" : uid == 2000 ? " (ADB/shell)" : " (other)"));
            append("Backend identity only; no privileged pointer call made.");
        } catch (Exception | LinkageError e) {
            append("Shizuku: " + e.getClass().getSimpleName());
        }
    }

    private void localCursor() {
        Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xffff00b4);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(6);
        new Canvas(bitmap).drawCircle(24, 24, 18, paint);
        control.setPointerIcon(PointerIcon.create(bitmap, 24, 24));
        append("Local control enabled on the hover area only.");
    }

    @Override protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener);
        Shizuku.removeBinderReceivedListener(receivedListener);
        Shizuku.removeBinderDeadListener(deadListener);
        super.onDestroy();
    }
}
