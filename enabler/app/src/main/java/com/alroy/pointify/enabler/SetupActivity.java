package com.alroy.pointify.enabler;

import android.app.Activity;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.PointerIcon;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Toast;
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
    private CheckBox launcherIcon;
    private boolean updatingIcon;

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
        launcherIcon = new CheckBox(this);
        launcherIcon.setText(R.string.setup_show_icon);
        launcherIcon.setOnCheckedChangeListener((button, checked) -> {
            if (updatingIcon) return;
            try {
                getPackageManager().setComponentEnabledSetting(launcherComponent(),
                        checked ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
            } catch (RuntimeException error) {
                Toast.makeText(this, R.string.setup_icon_failed, Toast.LENGTH_LONG).show();
                syncIcon();
            }
        });
        content.addView(launcherIcon);
        setContentView(scroll);
    }

    @Override protected void onStart() {
        super.onStart();
        syncIcon();
        update();
    }

    private ComponentName launcherComponent() {
        return new ComponentName(this, getPackageName() + ".Launcher");
    }

    private void syncIcon() {
        updatingIcon = true;
        launcherIcon.setChecked(getPackageManager().getComponentEnabledSetting(launcherComponent())
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED);
        updatingIcon = false;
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
            String result;
            try { result = inspect(); }
            catch (RuntimeException error) {
                result = getString(R.string.setup_check_failed, error.getClass().getSimpleName());
            }
            final String diagnostic = result;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                status.setText(diagnostic);
                refresh.setEnabled(true);
            });
        });
    }

    private String inspect() {
        boolean installed = false;
        boolean signed = false;
        boolean samsungApi = false;
        boolean bridge = false;
        long hostReadyAt = -1L;
        String bridgeError = null;
        PackageManager pm = getPackageManager();
        for (String host : new String[] {BridgeProvider.MAIN, BridgeProvider.PREVIEW}) {
            try {
                pm.getPackageInfo(host, 0);
                installed = true;
                signed |= BridgeProvider.trustedHostSigner(pm, host);
            } catch (PackageManager.NameNotFoundException absent) { /* Host missing. */ }
        }
        try {
            PointerIcon.class.getMethod("semSetDefaultPointerIcon", int.class, PointerIcon.class);
            samsungApi = true;
        } catch (NoSuchMethodException absent) { /* No OEM API. */ }
        boolean eligible = RuntimeEligibility.pixel(Build.VERSION.SDK_INT, Build.TYPE, Build.MANUFACTURER,
                Build.BRAND, Build.MODEL, Build.SUPPORTED_ABIS) || "userdebug".equals(Build.TYPE)
                && Build.SUPPORTED_ABIS.length > 0
                && "x86_64".equals(Build.SUPPORTED_ABIS[0])
                && (Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish"));
        if (eligible && installed && signed) {
            try {
                Bundle result = getContentResolver().call(BridgeProvider.URI, "health", null, null);
                bridge = result != null && result.getBoolean("bridgePresent");
                if (result == null) bridgeError = "Empty response";
                else hostReadyAt = result.getLong("hostReadyAt", -1L);
            } catch (Exception error) { bridgeError = error.getClass().getSimpleName(); }
        }
        SetupState state = SetupState.resolve(BackendSpec.forSdk(Build.VERSION.SDK_INT) != null,
                samsungApi, installed, signed, eligible, bridge);
        String diagnostic = getString(message(state));
        if (bridgeError != null) diagnostic += "\n\n" + getString(R.string.setup_check_failed, bridgeError);
        if (state == SetupState.BRIDGE_PRESENT) {
            if (hostReadyAt >= 0 && hostReadyAt <= SystemClock.elapsedRealtime()) {
                long seconds = (SystemClock.elapsedRealtime() - hostReadyAt) / 1000;
                diagnostic = getString(R.string.setup_host_confirmed, seconds);
            } else {
                diagnostic = getString(R.string.setup_host_not_seen);
            }
        }
        return diagnostic;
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
