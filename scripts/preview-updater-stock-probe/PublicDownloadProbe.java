package com.alroy.pointify.downloadprobe;

import android.app.DownloadManager;
import android.app.Instrumentation;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.File;
import java.io.InputStream;
import java.security.MessageDigest;

public final class PublicDownloadProbe extends Instrumentation {
    private static final String URL = "https://github.com/alroy214/Pointify/releases/download/pointify-pr-613-50865829635-2/Pointify.0.2.34.Preview.1476.apk";
    private static final long EXPECTED_BYTES = 6306545;
    private static final String EXPECTED_SHA = "0f5b8a0ae8195a105a635052fffb69b6ff1d8da907af896d8f6080805a50fc14";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    private void report(String stat, int providerStatus, int reason, long bytes) {
        Bundle b = new Bundle();
        b.putString("probe", stat + ";status=" + providerStatus + ";reason=" + reason + ";bytes=" + bytes);
        sendStatus(2, b);
    }

    @Override public void onStart() {
        String terminal = "probe_exception";
        int status = 0, reason = 0;
        long id = -1, bytes = 0;
        DownloadManager dm = null;
        File stage = null;
        try {
            Context context = getTargetContext();
            dm = context.getSystemService(DownloadManager.class);
            File dir = context.getExternalFilesDir(null);
            terminal = "destination";
            if (dm == null || dir == null || dir.getUsableSpace() < EXPECTED_BYTES) throw new IllegalStateException();
            stage = File.createTempFile("update-", ".part", dir);
            if (!stage.delete()) throw new IllegalStateException();
            terminal = "enqueue";
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(URL))
                    .setTitle("Pointify Preview download rehearsal")
                    .setMimeType("application/octet-stream")
                    .setDestinationInExternalFilesDir(context, null, stage.getName())
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN);
            id = dm.enqueue(request);
            report("enqueued", 0, 0, 0);
            terminal = "query_timeout";
            long deadline = SystemClock.elapsedRealtime() + 65_000;
            int previousStatus = -1, previousReason = -1;
            while (SystemClock.elapsedRealtime() < deadline) {
                try (Cursor row = dm.query(new DownloadManager.Query().setFilterById(id))) {
                    if (row == null || !row.moveToFirst()) {
                        SystemClock.sleep(250);
                        continue;
                    }
                    status = row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    reason = row.getInt(row.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                    bytes = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                }
                if (status != previousStatus || reason != previousReason) {
                    report("provider", status, reason, bytes);
                    previousStatus = status;
                    previousReason = reason;
                }
                if (status == DownloadManager.STATUS_FAILED) {
                    terminal = "provider_failed";
                    break;
                }
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    terminal = "public_bytes_unverified";
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    long copied = 0;
                    try (InputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(dm.openDownloadedFile(id))) {
                        byte[] buffer = new byte[32768];
                        for (int amount; (amount = stream.read(buffer)) != -1;) {
                            copied += amount;
                            if (copied > EXPECTED_BYTES || SystemClock.elapsedRealtime() >= deadline) throw new IllegalStateException();
                            digest.update(buffer, 0, amount);
                        }
                    }
                    StringBuilder hex = new StringBuilder();
                    for (byte value : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
                    if (bytes == EXPECTED_BYTES && copied == EXPECTED_BYTES && EXPECTED_SHA.contentEquals(hex)) {
                        terminal = "exact_public_bytes";
                    }
                    break;
                }
                SystemClock.sleep(250);
            }
        } catch (SecurityException failure) {
            terminal = "security_at_" + terminal;
        } catch (Exception ignored) {
            // Fixed phase only; no exception text, endpoint body or device details.
        } finally {
            if (id >= 0 && dm != null) {
                try { dm.remove(id); } catch (RuntimeException ignored) {}
            }
            if (stage != null) stage.delete();
            report(terminal, status, reason, bytes);
            finish("exact_public_bytes".equals(terminal) ? -1 : 0, new Bundle());
        }
    }
}
