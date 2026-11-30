package com.saathi.app.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saathi.app.auth.LoginGateway
import com.saathi.app.auth.LoginOutcome
import com.saathi.protocol.AuthLimits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Every message shown on the login screen. Hindi first (the user's script), with an English echo,
 * following the Saathi copy rules: plain words, Saathi takes the blame, always a next step.
 */
enum class LoginMessage(val hindi: String, val english: String) {
    EMAIL_REQUIRED("ईमेल लिखिए।", "Please enter the email."),
    EMAIL_INVALID("यह ईमेल सही नहीं लग रहा। एक बार देख लीजिए।", "This email doesn't look right."),
    PASSWORD_REQUIRED("पासवर्ड लिखिए।", "Please enter the password."),
    INVALID_CREDENTIALS("ईमेल या पासवर्ड सही नहीं है। फिर से लिखकर देखिए।", "Email or password is incorrect."),
    TOO_MANY_ATTEMPTS("बहुत बार कोशिश हो गई। एक मिनट रुककर फिर कोशिश कीजिए।", "Too many tries. Wait a minute and try again."),
    NO_INTERNET("इंटरनेट नहीं मिल रहा। कनेक्शन देखकर फिर कोशिश कीजिए।", "No internet. Check the connection and try again."),
    SERVER_PROBLEM("माफ़ कीजिए, मेरी तरफ़ से गड़बड़ हुई। थोड़ी देर बाद फिर कोशिश कीजिए।", "Sorry, something went wrong on our side. Try again soon."),
}

data class LoginUiState(
    val email: String = "",
    val password: String = "",
    val passwordVisible: Boolean = false,
    val emailError: LoginMessage? = null,
    val passwordError: LoginMessage? = null,
    /** Error for the whole form (wrong credentials, network, server). */
    val formError: LoginMessage? = null,
    val loading: Boolean = false,
)

class LoginViewModel(private val gateway: LoginGateway) : ViewModel() {

    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    fun onEmailChange(value: String) = _state.update {
        it.copy(email = value.take(AuthLimits.MAX_EMAIL_LENGTH), emailError = null, formError = null)
    }

    fun onPasswordChange(value: String) = _state.update {
        it.copy(password = value.take(AuthLimits.MAX_PASSWORD_LENGTH), passwordError = null, formError = null)
    }

    fun onTogglePasswordVisible() = _state.update { it.copy(passwordVisible = !it.passwordVisible) }

    fun onSubmit() {
        val current = _state.value
        if (current.loading) return

        val email = current.email.trim()
        val emailError = when {
            email.isEmpty() -> LoginMessage.EMAIL_REQUIRED
            !EMAIL_PATTERN.matches(email) -> LoginMessage.EMAIL_INVALID
            else -> null
        }
        val passwordError = if (current.password.isEmpty()) LoginMessage.PASSWORD_REQUIRED else null
        if (emailError != null || passwordError != null) {
            _state.update { it.copy(emailError = emailError, passwordError = passwordError, formError = null) }
            return
        }

        _state.update { it.copy(loading = true, formError = null) }
        viewModelScope.launch {
            val outcome = gateway.login(email, current.password)
            _state.update {
                when (outcome) {
                    // The app switches to the home screen through AuthRepository.session; clear the password.
                    is LoginOutcome.Success -> it.copy(loading = false, password = "")
                    LoginOutcome.InvalidCredentials -> it.copy(loading = false, formError = LoginMessage.INVALID_CREDENTIALS)
                    LoginOutcome.TooManyAttempts -> it.copy(loading = false, formError = LoginMessage.TOO_MANY_ATTEMPTS)
                    LoginOutcome.NoInternet -> it.copy(loading = false, formError = LoginMessage.NO_INTERNET)
                    LoginOutcome.ServerProblem -> it.copy(loading = false, formError = LoginMessage.SERVER_PROBLEM)
                }
            }
        }
    }

    companion object {
        private val EMAIL_PATTERN = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

        fun factory(gateway: LoginGateway): ViewModelProvider.Factory = viewModelFactory {
            initializer { LoginViewModel(gateway) }
        }
    }
}
