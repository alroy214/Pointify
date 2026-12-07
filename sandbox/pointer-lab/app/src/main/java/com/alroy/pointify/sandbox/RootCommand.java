package com.alroy.pointify.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Internal fixed-command runner. No external entry point or user-supplied arguments. */
final class RootCommand {
    private static final int LIMIT = 24000;
    private RootCommand() {}

    static String run(String command) {
        Process process = null;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        String status = "not started";
        Thread drain = null;
        try {
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            final InputStream stream = process.getInputStream();
            drain = new Thread(() -> {
                byte[] bytes = new byte[1024];
                try {
                    int count;
                    while ((count = stream.read(bytes)) != -1) {
                        synchronized (output) {
                            int remaining = LIMIT - output.size();
                            if (remaining > 0) output.write(bytes, 0, Math.min(count, remaining));
                        }
                    }
                } catch (Exception ignored) {
                    // Stream may be closed when the probe is cancelled.
                }
            }, "sandbox-probe-output");
            drain.setDaemon(true);
            drain.start();
            boolean completed = process.waitFor(20, TimeUnit.SECONDS);
            status = completed ? "exit=" + process.exitValue() : "timeout (20s)";
            if (completed) drain.join(1000);
        } catch (Exception e) {
            status = "error=" + e.getClass().getSimpleName();
        } finally {
            if (process != null) {
                process.destroyForcibly();
                try { process.getInputStream().close(); } catch (Exception ignored) {}
            }
        }
        synchronized (output) {
            return "ROOT native probe: " + status + "\n"
                + new String(output.toByteArray(), StandardCharsets.UTF_8)
                + (output.size() == LIMIT ? "\n[output truncated]" : "");
        }
    }
}
