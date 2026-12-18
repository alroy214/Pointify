package com.alroy.foundation.preferences;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class PreferencePolicyContractTest {
    private PreferencePolicyContractTest() {}

    public static void main(String[] args) {
        List<String> languages = Arrays.asList("en", "he", "es", "pt-BR", "zh-Hant");
        expect("", PreferencePolicy.normalizeLocaleTag(null, languages));
        expect("", PreferencePolicy.normalizeLocaleTag("", languages));
        expect("", PreferencePolicy.normalizeLocaleTag("en-invalid!", languages));
        expect("", PreferencePolicy.normalizeLocaleTag("en-US", languages));
        expect("", PreferencePolicy.normalizeLocaleTag("es", Collections.singleton("he")));
        expect("", PreferencePolicy.normalizeLocaleTag("x-test", languages));
        expect("he", PreferencePolicy.normalizeLocaleTag("iw", languages));
        expect("he", PreferencePolicy.normalizeLocaleTag("HE", Collections.singleton("iw")));
        expect("pt-BR", PreferencePolicy.normalizeLocaleTag("pt-br", languages));
        expect("zh-Hant", PreferencePolicy.normalizeLocaleTag("ZH-hant", languages));
        expect(true, PreferencePolicy.isSupportedLocaleSelection("", languages));
        expect(true, PreferencePolicy.isSupportedLocaleSelection("iw", languages));
        expect(false, PreferencePolicy.isSupportedLocaleSelection(null, languages));
        expect(false, PreferencePolicy.isSupportedLocaleSelection(" ", languages));
        expect(false, PreferencePolicy.isSupportedLocaleSelection("es-MX", languages));
        expect(false, PreferencePolicy.isSupportedLocaleSelection("en-invalid!", languages));

        for (PreferencePolicy.ThemeMode mode : PreferencePolicy.ThemeMode.values()) {
            expect(mode, PreferencePolicy.ThemeMode.fromWire(mode.wireValue(), PreferencePolicy.ThemeMode.SYSTEM));
        }
        expect("system", PreferencePolicy.ThemeMode.SYSTEM.wireValue());
        expect("light", PreferencePolicy.ThemeMode.LIGHT.wireValue());
        expect("dark", PreferencePolicy.ThemeMode.DARK.wireValue());
        expect(PreferencePolicy.ThemeMode.DARK, PreferencePolicy.ThemeMode.fromWire(null, PreferencePolicy.ThemeMode.DARK));
        expect(PreferencePolicy.ThemeMode.LIGHT, PreferencePolicy.ThemeMode.fromWire("future", PreferencePolicy.ThemeMode.LIGHT));
        expect(false, PreferencePolicy.resolveDarkTheme(PreferencePolicy.ThemeMode.SYSTEM, false));
        expect(true, PreferencePolicy.resolveDarkTheme(PreferencePolicy.ThemeMode.SYSTEM, true));
        expect(false, PreferencePolicy.resolveDarkTheme(PreferencePolicy.ThemeMode.LIGHT, true));
        expect(true, PreferencePolicy.resolveDarkTheme(PreferencePolicy.ThemeMode.DARK, false));

        expect("app", PreferencePolicy.ColorMode.APP.wireValue());
        expect(PreferencePolicy.ColorMode.APP, PreferencePolicy.ColorMode.fromWire("unknown", PreferencePolicy.ColorMode.APP));
        expect(PreferencePolicy.ColorMode.APP, PreferencePolicy.ColorMode.fromWire(null, PreferencePolicy.ColorMode.APP));
        expect(false, PreferencePolicy.useDynamicColors(PreferencePolicy.ColorMode.APP, 37));
        String savedDynamic = "dynamic";
        PreferencePolicy.ColorMode requested = PreferencePolicy.ColorMode.fromWire(savedDynamic, PreferencePolicy.ColorMode.APP);
        expect(false, PreferencePolicy.useDynamicColors(requested, 30));
        expect(savedDynamic, requested.wireValue());
        expect(true, PreferencePolicy.useDynamicColors(requested, 31));
        expect(true, PreferencePolicy.useDynamicColors(requested, 37));
        System.out.println("Preference policy contract passed");
    }

    private static void expect(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }
}
