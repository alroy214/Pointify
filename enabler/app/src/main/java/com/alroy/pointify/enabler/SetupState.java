package com.alroy.pointify.enabler;

/** Diagnostic facts only. Bridge publication is not proof of host hook readiness. */
enum SetupState {
    UNSUPPORTED_API, SAMSUNG_NATIVE_CANDIDATE, HOST_MISSING, HOST_SIGNATURE_MISMATCH,
    PHYSICAL_LAB_ONLY, BRIDGE_UNAVAILABLE, BRIDGE_PRESENT;

    static SetupState resolve(boolean apiKnown, boolean samsungApiVisible, boolean hostInstalled,
                              boolean sameSignature, boolean labRuntime, boolean bridgePresent) {
        if (!apiKnown) return UNSUPPORTED_API;
        if (samsungApiVisible) return SAMSUNG_NATIVE_CANDIDATE;
        if (!hostInstalled) return HOST_MISSING;
        if (!sameSignature) return HOST_SIGNATURE_MISMATCH;
        if (!labRuntime) return PHYSICAL_LAB_ONLY;
        return bridgePresent ? BRIDGE_PRESENT : BRIDGE_UNAVAILABLE;
    }
}
