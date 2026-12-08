package com.alroy.pointify.enabler;
import org.junit.Test;
import static org.junit.Assert.*;
public final class BackendSpecTest {
    @Test public void routesOnlyExplicitCompatibilityTargets() {
        assertSame(BackendSpec.LEGACY, BackendSpec.forSdk(29));
        assertSame(BackendSpec.LEGACY, BackendSpec.forSdk(30));
        assertSame(BackendSpec.LEGACY, BackendSpec.forSdk(31));
        assertSame(BackendSpec.LEGACY, BackendSpec.forSdk(32));
        assertSame(BackendSpec.TRANSITIONAL, BackendSpec.forSdk(33));
        assertSame(BackendSpec.TRANSITIONAL, BackendSpec.forSdk(34));
        assertSame(BackendSpec.MODERN, BackendSpec.forSdk(35));
        assertSame(BackendSpec.MODERN, BackendSpec.forSdk(36));
        assertSame(BackendSpec.MODERN, BackendSpec.forSdk(37));
        for (int sdk : new int[]{1,28,38,99}) assertNull(BackendSpec.forSdk(sdk));
    }
}
