package com.alroy.pointify.community

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityAccountControllerTest {
    private val dispatcher = StandardTestDispatcher()
    private class Gateway : CommunityAccountGateway {
        var identity: AccountIdentity? = null
        var calls = 0
        var gate: CompletableDeferred<Unit>? = null
        var fail = false
        var cleanup = true
        var googleError: Exception? = null
        var noSession = false
        override fun currentIdentity() = identity
        override suspend fun emailSignIn(email: String, password: String) {
            calls++
            gate?.await()
            if (fail) error("private provider message")
            if (!noSession) identity = AccountIdentity("viewer",false)
        }
        override suspend fun createAccount(email: String, password: String) {
            calls++
            if (fail) error("private provider message")
            if (!noSession) identity = AccountIdentity("new-account", false)
        }
        override suspend fun googleSignIn() {
            googleError?.let { throw it }
            if (!noSession) identity = AccountIdentity("google", true)
        }
        override suspend fun sendVerification() = Unit
        override suspend fun refreshVerification() { identity = identity?.copy(verified=true) }
        override suspend fun resetPassword(email: String) = Unit
        override suspend fun signOut(): Boolean { identity = null; return cleanup }
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    @Test fun serializesSignInAndRejectsSecondAccount() = runTest(dispatcher) {
        val gateway = Gateway().also { it.gate = CompletableDeferred() }
        val changes = mutableListOf<AccountIdentity?>()
        val vm = CommunityAccountController(gateway) { changes.add(it) }
        vm.emailSignIn("a@example.invalid","password")
        vm.emailSignIn("b@example.invalid","password")
        runCurrent()
        assertTrue(vm.state.value.busy)
        assertEquals(1,gateway.calls)
        gateway.gate?.complete(Unit); runCurrent()
        assertEquals(CommunityAccountStatus.UNVERIFIED,vm.state.value.status)
        vm.googleSignIn(); runCurrent()
        assertEquals(listOf(AccountIdentity("viewer",false)),changes)
    }
    @Test fun verifiesAndClearsSessionEvenIfCredentialCleanupFails() = runTest(dispatcher) {
        val gateway = Gateway().also { it.identity = AccountIdentity("viewer",false); it.cleanup=false }
        val changes = mutableListOf<AccountIdentity?>()
        val vm = CommunityAccountController(gateway) { changes.add(it) }
        vm.sendVerification(); runCurrent()
        assertTrue(vm.state.value.requestSent)
        vm.refreshVerification(); runCurrent()
        assertEquals(CommunityAccountStatus.VERIFIED,vm.state.value.status)
        vm.signOut(); runCurrent()
        assertEquals(CommunityAccountStatus.SIGNED_OUT,vm.state.value.status)
        assertTrue(vm.state.value.failed)
        assertEquals(listOf(AccountIdentity("viewer",false),AccountIdentity("viewer",true),null),changes)
    }
    @Test fun closingCancelsPendingSignInAndPreventsReentry() = runTest(dispatcher) {
        val gateway = Gateway().also { it.gate = CompletableDeferred() }
        val changes = mutableListOf<AccountIdentity?>()
        val vm = CommunityAccountController(gateway) { changes.add(it) }
        vm.emailSignIn("a@example.invalid","password")
        runCurrent()
        assertTrue(vm.state.value.busy)
        vm.close()
        gateway.gate?.complete(Unit)
        runCurrent()
        gateway.identity = AccountIdentity("late",true)
        vm.syncIdentity()
        vm.googleSignIn()
        runCurrent()
        assertEquals(listOf<AccountIdentity?>(null),changes)
        assertEquals(CommunityAccountUi(),vm.state.value)
        assertEquals(1,gateway.calls)
    }
    @Test fun googleCancellationIsNotAnAccountFailureAndAllowsRetry() = runTest(dispatcher) {
        val gateway = Gateway().also {
            it.googleError = CommunityGoogleSignInException(GoogleSignInProblem.CANCELED)
        }
        val changes = mutableListOf<AccountIdentity?>()
        val vm = CommunityAccountController(gateway) { changes.add(it) }
        vm.googleSignIn()
        runCurrent()
        assertEquals(GoogleSignInProblem.CANCELED, vm.state.value.googleProblem)
        assertEquals(CommunityAccountStatus.SIGNED_OUT, vm.state.value.status)
        assertFalse(vm.state.value.failed)
        assertFalse(vm.state.value.busy)
        assertTrue(changes.isEmpty())

        gateway.googleError = null
        vm.googleSignIn()
        runCurrent()
        assertNull(vm.state.value.googleProblem)
        assertEquals(CommunityAccountStatus.VERIFIED, vm.state.value.status)
        assertEquals(listOf(AccountIdentity("google", true)), changes)
    }

    @Test fun googleProblemsAreTypedWithoutProviderDetailsAndClearOnNewAction() = runTest(dispatcher) {
        val gateway = Gateway()
        val vm = CommunityAccountController(gateway) {}
        val cases = listOf(
            CommunityGoogleSignInException(GoogleSignInProblem.UNAVAILABLE) to GoogleSignInProblem.UNAVAILABLE,
            CommunityGoogleSignInException(GoogleSignInProblem.ACCOUNT_NOT_AVAILABLE) to
                GoogleSignInProblem.ACCOUNT_NOT_AVAILABLE,
            IllegalStateException("raw private provider error") to GoogleSignInProblem.FAILED,
        )
        for ((error, expected) in cases) {
            gateway.googleError = error
            vm.googleSignIn()
            runCurrent()
            assertEquals(expected, vm.state.value.googleProblem)
            assertEquals(CommunityAccountStatus.SIGNED_OUT, vm.state.value.status)
            assertFalse(vm.state.value.failed)
        }
        vm.resetPassword("a@example.invalid")
        runCurrent()
        assertTrue(vm.state.value.requestSent)
        assertNull(vm.state.value.googleProblem)
    }

    @Test fun successfulProviderReturnWithoutIdentityIsNotSilentSuccess() = runTest(dispatcher) {
        val gateway = Gateway().also { it.noSession = true }
        val changes = mutableListOf<AccountIdentity?>()
        val vm = CommunityAccountController(gateway) { changes.add(it) }

        vm.googleSignIn()
        runCurrent()
        assertEquals(CommunityAccountStatus.SIGNED_OUT, vm.state.value.status)
        assertEquals(GoogleSignInProblem.FAILED, vm.state.value.googleProblem)
        assertFalse(vm.state.value.busy)

        vm.emailSignIn("a@example.invalid", "password")
        runCurrent()
        assertEquals(CommunityAccountStatus.SIGNED_OUT, vm.state.value.status)
        assertTrue(vm.state.value.failed)
        assertNull(vm.state.value.googleProblem)
        assertTrue(changes.isEmpty())

        gateway.noSession = false
        vm.googleSignIn()
        runCurrent()
        assertEquals(CommunityAccountStatus.VERIFIED, vm.state.value.status)
        assertNull(vm.state.value.googleProblem)
        assertFalse(vm.state.value.failed)
        assertEquals(listOf(AccountIdentity("google", true)), changes)
    }

    @Test fun registrationRequiresIdentityAndDoesNotGrantVerification() = runTest(dispatcher) {
        val gateway = Gateway().also { it.noSession = true }
        val vm = CommunityAccountController(gateway) {}
        vm.createAccount("new@example.invalid", "password")
        runCurrent()
        assertTrue(vm.state.value.failed)
        assertEquals(CommunityAccountStatus.SIGNED_OUT, vm.state.value.status)

        gateway.noSession = false
        vm.createAccount("new@example.invalid", "password")
        runCurrent()
        assertEquals(CommunityAccountStatus.UNVERIFIED, vm.state.value.status)
        assertFalse(vm.state.value.failed)
        vm.createAccount("second@example.invalid", "password")
        runCurrent()
        assertEquals(2, gateway.calls)
    }

    @Test fun failuresAndResetDoNotAdmitUser() = runTest(dispatcher) {
        val gateway = Gateway().also { it.fail=true }
        val vm = CommunityAccountController(gateway) {}
        vm.emailSignIn("a@example.invalid","password"); runCurrent()
        assertEquals(CommunityAccountStatus.SIGNED_OUT,vm.state.value.status)
        assertTrue(vm.state.value.failed)
        vm.resetPassword("a@example.invalid"); runCurrent()
        assertTrue(vm.state.value.requestSent)
        assertFalse(vm.state.value.failed)
        assertEquals(CommunityAccountStatus.SIGNED_OUT,vm.state.value.status)
    }
}
