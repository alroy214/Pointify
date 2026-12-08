package com.alroy.pointify.enabler;
import org.junit.Test;
import static org.junit.Assert.*;
public final class RuntimeEligibilityTest {
    private static final String[] ARM = {"arm64-v8a"};
    @Test public void pixelTargetsKnownApis() {
        for (int api = 29; api <= 37; api++)
            assertTrue(RuntimeEligibility.pixel(api,"user","Google","google","Pixel 9 Pro",ARM));
    }
    @Test public void rejectsUnknownOrOtherRuntime() {
        assertFalse(RuntimeEligibility.pixel(38,"user","Google","google","Pixel 9 Pro",ARM));
        assertFalse(RuntimeEligibility.pixel(37,"user","samsung","samsung","SM-G973F",ARM));
        assertFalse(RuntimeEligibility.pixel(37,"userdebug","Google","google","Pixel 9 Pro",ARM));
        assertFalse(RuntimeEligibility.pixel(37,"user","Google","google","Pixel 9 Pro",new String[]{"x86_64"}));
        assertFalse(RuntimeEligibility.pixel(37,"user","Google","google","Other",ARM));
    }
}
