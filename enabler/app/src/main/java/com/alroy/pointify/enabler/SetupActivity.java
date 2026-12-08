package com.alroy.pointify.enabler;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.PointerIcon;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Setup and read-only diagnostics; no root request or cursor editor. */
public final class SetupActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView status;
    private Button refresh;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        scroll.addView(content);
        addHeading(content, R.string.setup_title, 24);
        addText(content, getString(R.string.setup_version, Build.VERSION.SDK_INT), 14);
        status = addText(content, getString(R.string.setup_checking), 18);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        refresh = new Button(this);
        refresh.setText(R.string.setup_refresh);
        refresh.setOnClickListener(v -> update());
        content.addView(refresh);
        addHeading(content, R.string.setup_instructions_title, 20);
        addText(content, getString(R.string.setup_instructions), 16);
        addHeading(content, R.string.setup_restore_title, 20);
        addText(content, getString(R.string.setup_restore), 16);
        addHeading(content, R.string.setup_scope_title, 20);
        addText(content, getString(R.string.setup_scope_limit), 16);
        setContentView(scroll);
    }

    @Override protected void onStart() {
        super.onStart();
        update();
    }

    private void addHeading(LinearLayout content, int text, int sp) {
        addText(content, getString(text), sp).setAccessibilityHeading(true);
    }

    private TextView addText(LinearLayout content, String text, int sp) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sp);
        int bottom = (int) (16 * getResources().getDisplayMetrics().density);
        view.setPadding(0, 0, 0, bottom);
        content.addView(view);
        return view;
    }

    private void update() {
        if (!refresh.isEnabled()) return;
        refresh.setEnabled(false);
        status.setText(R.string.setup_checking);
        worker.execute(() -> {
            final SetupState result = inspect();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                status.setText(message(result));
                refresh.setEnabled(true);
            });
        });
    }

    private SetupState inspect() {
        boolean installed = false;
        boolean signed = false;
        boolean samsungApi = false;
        boolean bridge = false;
        PackageManager pm = getPackageManager();
        try {
            pm.getPackageInfo(BridgeProvider.MAIN, 0);
            installed = true;
            signed = pm.checkSignatures(BridgeProvider.MAIN, getPackageName())
                    == PackageManager.SIGNATURE_MATCH;
        } catch (Exception ignored) { }
        try {
            PointerIcon.class.getMethod("semSetDefaultPointerIcon", int.class, PointerIcon.class);
            samsungApi = true;
        } catch (Exception ignored) { }
        boolean eligible = RuntimeEligibility.pixel(Build.VERSION.SDK_INT, Build.TYPE, Build.MANUFACTURER,
                Build.BRAND, Build.MODEL, Build.SUPPORTED_ABIS) || "userdebug".equals(Build.TYPE)
                && Build.SUPPORTED_ABIS.length > 0
                && "x86_64".equals(Build.SUPPORTED_ABIS[0])
                && (Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish"));
        if (eligible && installed && signed) {
            try {
                Bundle result = getContentResolver().call(BridgeProvider.URI, "health", null, null);
                bridge = result != null && result.getBoolean("bridgePresent");
            } catch (Exception ignored) { }
        }
        return SetupState.resolve(BackendSpec.forSdk(Build.VERSION.SDK_INT) != null,
                samsungApi, installed, signed, eligible, bridge);
    }

    private static int message(SetupState state) {
        switch (state) {
            case UNSUPPORTED_API: return R.string.setup_unsupported;
            case SAMSUNG_NATIVE_CANDIDATE: return R.string.setup_native;
            case HOST_MISSING: return R.string.setup_host_missing;
            case HOST_SIGNATURE_MISMATCH: return R.string.setup_signature_mismatch;
            case UNSUPPORTED_RUNTIME: return R.string.setup_unsupported_runtime;
            case BRIDGE_PRESENT: return R.string.setup_bridge_present;
            default: return R.string.setup_bridge_unavailable;
        }
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
