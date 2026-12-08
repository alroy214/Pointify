package com.alroy.pointify.enabler;

/** Deliberate initial physical target: Google Pixel ARM64 stock user builds on known backend families.
 * Identity alone is not compatibility certification; system-server resolves the actual ABI before hooking.
 */
final class RuntimeEligibility {
    private RuntimeEligibility() {}
    static boolean pixel(int sdk, String type, String manufacturer, String brand, String model, String[] abis) {
        return BackendSpec.forSdk(sdk) != null && "user".equals(type)
                && "Google".equalsIgnoreCase(manufacturer) && "google".equalsIgnoreCase(brand)
                && model != null && model.startsWith("Pixel ")
                && abis != null && abis.length > 0 && "arm64-v8a".equals(abis[0]);
    }
}
