package com.alroy.pointify.enabler;

/** Diagnostic facts only. Bridge publication is not proof of host hook readiness. */
enum SetupState {
    UNSUPPORTED_API, SAMSUNG_NATIVE_CANDIDATE, HOST_MISSING, HOST_SIGNATURE_MISMATCH,
    UNSUPPORTED_RUNTIME, BRIDGE_UNAVAILABLE, BRIDGE_PRESENT;

    static SetupState resolve(boolean apiKnown, boolean samsungApiVisible, boolean hostInstalled,
                              boolean sameSignature, boolean eligibleRuntime, boolean bridgePresent) {
        if (!apiKnown) return UNSUPPORTED_API;
        if (samsungApiVisible) return SAMSUNG_NATIVE_CANDIDATE;
        if (!hostInstalled) return HOST_MISSING;
        if (!sameSignature) return HOST_SIGNATURE_MISMATCH;
        if (!eligibleRuntime) return UNSUPPORTED_RUNTIME;
        return bridgePresent ? BRIDGE_PRESENT : BRIDGE_UNAVAILABLE;
    }
}
