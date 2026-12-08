package com.alroy.pointify.enabler;

/** Deliberate test allowlist, not a claim about intermediate Android versions. */
enum BackendSpec {
    LEGACY("com.android.server.input.InputManagerService", "getPointerIcon", 1),
    MODERN("com.android.server.input.PointerIconCache", "getLoadedPointerIcon", 2);

    final String owner;
    final String callback;
    final int arguments;

    BackendSpec(String owner, String callback, int arguments) {
        this.owner = owner;
        this.callback = callback;
        this.arguments = arguments;
    }

    static BackendSpec forSdk(int sdk) {
        switch (sdk) {
            case 29: case 31: return LEGACY;
            case 36: case 37: return MODERN;
            default: return null;
        }
    }
}
