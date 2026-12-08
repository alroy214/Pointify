package com.alroy.pointify.enabler;

import android.app.Activity;
import android.os.Bundle;
import android.os.Build;
import android.widget.TextView;

/** Setup only; this APK never stores cursor designs. */
public final class SetupActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        text.setPadding(padding, padding, padding, padding);
        text.setTextSize(18);
        text.setText("Pointify Enabler\n\nDevelopment build — not active\nAndroid API "
                + Build.VERSION.SDK_INT
                + "\n\nThe companion will enable the existing Pointify app. "
                + "This build has no cursor editor and cannot change your system cursor.");
        setContentView(text);
    }
}
