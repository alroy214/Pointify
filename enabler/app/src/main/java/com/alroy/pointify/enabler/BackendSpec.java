package com.alroy.pointify.enabler;

/** Three AOSP backend families validated by isolated API29–37 smoke tests. */
enum BackendSpec {
    LEGACY("com.android.server.input.InputManagerService", "getPointerIcon", 1),
    TRANSITIONAL("com.android.server.input.InputManagerService", "getPointerIcon", 1),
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
            case 29: case 30: case 31: case 32: return LEGACY;
            case 33: case 34: return TRANSITIONAL;
            case 35: case 36: case 37: return MODERN;
            default: return null;
        }
    }
}
