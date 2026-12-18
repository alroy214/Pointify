package com.alroy.foundation.preferences;

import java.util.Collection;
import java.util.IllformedLocaleException;
import java.util.Locale;
import java.util.Objects;

/** Pure decision policy; does not load, persist, translate, or render Android settings. */
public final class PreferencePolicy {
    private static final int MIN_DYNAMIC_COLOR_API = 31;

    private PreferencePolicy() {}

    /**
     * Resolve a saved locale for display. Empty means System; unknown or unavailable
     * values resolve to System without granting permission to overwrite the saved choice.
     */
    public static String normalizeLocaleTag(String requestedTag, Collection<String> supportedTags) {
        Objects.requireNonNull(supportedTags, "supportedTags");
        String candidate = canonicalTag(requestedTag);
        if (candidate.isEmpty()) {
            return "";
        }
        for (String supportedTag : supportedTags) {
            if (candidate.equals(canonicalTag(supportedTag))) {
                return candidate;
            }
        }
        return "";
    }

    /** An explicit write is valid only for the empty System value or an advertised locale. */
    public static boolean isSupportedLocaleSelection(String requestedTag, Collection<String> supportedTags) {
        String normalized = normalizeLocaleTag(requestedTag, supportedTags);
        return "".equals(requestedTag) || !normalized.isEmpty();
    }

    private static String canonicalTag(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        try {
            Locale locale = new Locale.Builder().setLanguageTag(raw.trim()).build();
            return locale.getLanguage().isEmpty() || "und".equals(locale.getLanguage())
                    ? "" : locale.toLanguageTag();
        } catch (IllformedLocaleException ignored) {
            return "";
        }
    }

    public enum ThemeMode {
        SYSTEM("system"), LIGHT("light"), DARK("dark");

        private final String wire;

        ThemeMode(String wire) {
            this.wire = wire;
        }

        public String wireValue() {
            return wire;
        }

        public static ThemeMode fromWire(String raw, ThemeMode fallback) {
            Objects.requireNonNull(fallback, "fallback");
            for (ThemeMode value : values()) {
                if (value.wire.equals(raw)) {
                    return value;
                }
            }
            return fallback;
        }
    }

    public enum ColorMode {
        APP("app"), DYNAMIC("dynamic");

        private final String wire;

        ColorMode(String wire) {
            this.wire = wire;
        }

        public String wireValue() {
            return wire;
        }

        public static ColorMode fromWire(String raw, ColorMode fallback) {
            Objects.requireNonNull(fallback, "fallback");
            for (ColorMode value : values()) {
                if (value.wire.equals(raw)) {
                    return value;
                }
            }
            return fallback;
        }
    }

    public static boolean resolveDarkTheme(ThemeMode mode, boolean systemDark) {
        Objects.requireNonNull(mode, "mode");
        return mode == ThemeMode.DARK || (mode == ThemeMode.SYSTEM && systemDark);
    }

    /** A temporary false result never overrides the user's persisted selection. */
    public static boolean useDynamicColors(ColorMode mode, int sdkInt) {
        return Objects.requireNonNull(mode, "mode") == ColorMode.DYNAMIC
                && sdkInt >= MIN_DYNAMIC_COLOR_API;
    }
}
