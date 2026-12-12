# Issue #13: native display cache experiment

Owner observation on #95 Preview 359: QS OFF/ON can leave the custom cursor visible on HDMI but not on the tablet. Leaving and re-entering the affected screen restores it. This is evidence of an inconsistent refresh, not proof of separate persistent native overrides.

Base: #57 (`fix/13-display-targets`), not #95. This branch does not integrate unrelated UI/auth/AI work. The #57 Apply/Restore path supplies a reproduction without depending on the QS integration. The added log records successful OEM submissions, not native readback. No new permissions or unknown OEM transactions.

## Experiment

1. Turn off adaptive scaling and verify no tracker is running. Record firmware and public display IDs/densities.
2. Apply a visually distinct cursor from each screen; restore, then reapply. Observe both displays before and after the pointer leaves/re-enters the affected screen. Also compare a fresh window on the same display.
3. Apply two distinct sizes from different display contexts. Observe whether both remain distinct after repeated crossings, app exit and reconnect. Compare with the stock cursor and restore.
4. Correlate with the OEM submission logs and read-only input/display diagnostics. Distinguish a global default with stale per-display or per-window cache from true independent native registration.

Only replace the tracker after repeatable system-wide, service-free sizing and reliable Apply/Restore are verified on real hardware. Do not invoke speculative setters, change firmware, or treat the log as proof of visual success. No physical verification yet.
