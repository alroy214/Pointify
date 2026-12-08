package com.alroy.pointify.enabler;
import org.junit.Test;
import static org.junit.Assert.assertSame;

public final class SetupStateTest {
    @Test public void unsupportedCannotClaimReady() {
        assertSame(SetupState.UNSUPPORTED_API, SetupState.resolve(false,false,true,true,true,true));
    }
    @Test public void nativeRouteDoesNotRequireBridge() {
        assertSame(SetupState.SAMSUNG_NATIVE_CANDIDATE, SetupState.resolve(true,true,false,false,false,false));
    }
    @Test public void missingOrWrongHostIsNotReady() {
        assertSame(SetupState.HOST_MISSING, SetupState.resolve(true,false,false,false,true,true));
        assertSame(SetupState.HOST_SIGNATURE_MISMATCH, SetupState.resolve(true,false,true,false,true,true));
    }
    @Test public void runtimeGuardIsNotOverriddenByBridge() {
        assertSame(SetupState.UNSUPPORTED_RUNTIME, SetupState.resolve(true,false,true,true,false,true));
    }
    @Test public void bridgePresenceDoesNotClaimActive() {
        assertSame(SetupState.BRIDGE_UNAVAILABLE, SetupState.resolve(true,false,true,true,true,false));
        assertSame(SetupState.BRIDGE_PRESENT, SetupState.resolve(true,false,true,true,true,true));
    }
}