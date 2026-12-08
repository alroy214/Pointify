package com.alroy.pointify.enabler;
import org.junit.Test;
import static org.junit.Assert.*;
public final class BackendSpecTest {
    @Test public void routesOnlyExplicitCompatibilityTargets() {
        assertSame(BackendSpec.LEGACY, BackendSpec.forSdk(29));
        assertSame(BackendSpec.LEGACY, BackendSpec.forSdk(31));
        assertSame(BackendSpec.MODERN, BackendSpec.forSdk(36));
        assertSame(BackendSpec.MODERN, BackendSpec.forSdk(37));
        for (int sdk : new int[]{28,30,32,33,34,35,38}) assertNull(BackendSpec.forSdk(sdk));
    }
}
