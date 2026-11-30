package com.saathi.app.ui.login

import com.saathi.app.auth.LoginGateway
import com.saathi.app.auth.LoginOutcome
import com.saathi.protocol.LoginResponse
import com.saathi.protocol.UserDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    private class FakeGateway(var outcome: LoginOutcome = LoginOutcome.InvalidCredentials) : LoginGateway {
        val calls = mutableListOf<Pair<String, String>>()
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun login(email: String, password: String): LoginOutcome {
            calls += email to password
            gate?.await()
            return outcome
        }
    }

    private val success = LoginOutcome.Success(
        LoginResponse("a", 1, "r", 2, UserDto("id", "kamla@example.com", "Kamla")),
    )

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(gateway: FakeGateway, email: String, password: String) = LoginViewModel(gateway).apply {
        onEmailChange(email)
        onPasswordChange(password)
    }

    @Test
    fun emptyFieldsAreFlaggedWithoutCallingTheServer() {
        val gateway = FakeGateway()
        val vm = vm(gateway, "  ", "")
        vm.onSubmit()
        assertEquals(LoginMessage.EMAIL_REQUIRED, vm.state.value.emailError)
        assertEquals(LoginMessage.PASSWORD_REQUIRED, vm.state.value.passwordError)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun malformedEmailIsFlagged() {
        val gateway = FakeGateway()
        val vm = vm(gateway, "kamla.example.com", "x")
        vm.onSubmit()
        assertEquals(LoginMessage.EMAIL_INVALID, vm.state.value.emailError)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun sendsTrimmedEmailAndExactPassword() {
        val gateway = FakeGateway(success)
        vm(gateway, "  kamla@example.com ", " pass word ").onSubmit()
        assertEquals(listOf("kamla@example.com" to " pass word "), gateway.calls)
    }

    @Test
    fun wrongCredentialsShowTheMessageAndKeepThePassword() {
        val vm = vm(FakeGateway(LoginOutcome.InvalidCredentials), "kamla@example.com", "galat")
        vm.onSubmit()
        assertEquals(LoginMessage.INVALID_CREDENTIALS, vm.state.value.formError)
        assertFalse(vm.state.value.loading)
        assertEquals("galat", vm.state.value.password)
    }

    @Test
    fun eachFailureHasItsOwnMessage() {
        val cases = mapOf(
            LoginOutcome.TooManyAttempts to LoginMessage.TOO_MANY_ATTEMPTS,
            LoginOutcome.NoInternet to LoginMessage.NO_INTERNET,
            LoginOutcome.ServerProblem to LoginMessage.SERVER_PROBLEM,
        )
        for ((outcome, message) in cases) {
            val vm = vm(FakeGateway(outcome), "kamla@example.com", "x")
            vm.onSubmit()
            assertEquals(message, vm.state.value.formError)
        }
    }

    @Test
    fun successClearsThePassword() {
        val vm = vm(FakeGateway(success), "kamla@example.com", "sahi")
        vm.onSubmit()
        assertEquals("", vm.state.value.password)
        assertNull(vm.state.value.formError)
    }

    @Test
    fun ignoresDoubleSubmitWhileLoading() {
        val gateway = FakeGateway(success).apply { gate = CompletableDeferred() }
        val vm = vm(gateway, "kamla@example.com", "sahi")
        vm.onSubmit()
        assertTrue(vm.state.value.loading)
        vm.onSubmit()
        gateway.gate!!.complete(Unit)
        assertEquals(1, gateway.calls.size)
    }

    @Test
    fun typingClearsTheError() {
        val vm = vm(FakeGateway(LoginOutcome.InvalidCredentials), "kamla@example.com", "galat")
        vm.onSubmit()
        vm.onPasswordChange("galat2")
        assertNull(vm.state.value.formError)
    }
}
