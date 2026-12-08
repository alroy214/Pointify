package com.alroy.pointify.enabler;

import android.content.ContentProviderClient;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Process-lifetime worker, one in-flight publication, no input-thread Binder calls. */
final class BridgePublisher {
    private static final String TAG = "PointifyEnabler";
    private final Context context;
    private final CursorEndpoint endpoint;
    private final PublishSchedule schedule = new PublishSchedule();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "PointifyBridgePublisher");
        thread.setDaemon(true);
        return thread;
    });
    private boolean lastPublished;
    private String lastInstance;

    BridgePublisher(Context context, CursorEndpoint endpoint) {
        this.context = context;
        this.endpoint = endpoint;
    }

    void start() {
        worker.schedule(this::publish, PublishSchedule.INITIAL_MS, TimeUnit.MILLISECONDS);
    }

    private void publish() {
        boolean success = false;
        String instance = null;
        try (ContentProviderClient client =
                     context.getContentResolver().acquireUnstableContentProviderClient(BridgeProvider.URI)) {
            if (client != null) {
                Bundle request = new Bundle();
                request.putBinder("endpoint", endpoint);
                Bundle response = client.call("publish", null, request);
                if (response != null && response.getBoolean("ok")) {
                    instance = response.getString("instanceId");
                    success = instance != null && !instance.isEmpty();
                }
            }
        } catch (Exception error) {
            if (lastPublished) Log.w(TAG, "BRIDGE_NOT_READY", error);
        }
        if (success && lastInstance != null && !lastInstance.equals(instance)) {
            endpoint.publicationLost();
            lastPublished = false;
            Log.i(TAG, "BRIDGE_PROVIDER_REPLACED");
        }
        if (success) success = endpoint.publicationSucceeded();
        if (success) {
            lastInstance = instance;
            if (!lastPublished) Log.i(TAG, "BRIDGE_PUBLISHED");
        } else {
            endpoint.publicationLost();
            if (lastPublished) Log.w(TAG, "BRIDGE_PUBLICATION_LOST");
        }
        lastPublished = success;
        worker.schedule(this::publish, schedule.nextDelay(success), TimeUnit.MILLISECONDS);
    }
}
