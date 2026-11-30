package com.saathi.app.ui.login

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saathi.app.R
import com.saathi.app.ui.components.BilingualText
import com.saathi.app.ui.components.PrimaryButton
import com.saathi.app.ui.components.ProblemCard
import com.saathi.app.ui.theme.LocalSaathiColors
import com.saathi.app.ui.theme.SaathiSize
import com.saathi.app.ui.theme.SaathiTheme
import com.saathi.app.ui.theme.SaathiType

@Composable
fun LoginRoute(viewModel: LoginViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LoginScreen(
        state = state,
        onEmailChange = viewModel::onEmailChange,
        onPasswordChange = viewModel::onPasswordChange,
        onTogglePasswordVisible = viewModel::onTogglePasswordVisible,
        onSubmit = viewModel::onSubmit,
    )
}

/**
 * Login: two fields (email, password) and one button. Usually filled in once by a family member,
 * so the copy says so; the phone then stays signed in.
 */
@Composable
fun LoginScreen(
    state: LoginUiState,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onTogglePasswordVisible: () -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = LocalSaathiColors.current
    val focus = LocalFocusManager.current

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.saffronTint, colors.ground, colors.violetTint))),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = SaathiSize.sideMargin, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.saathi_namaste),
                contentDescription = null, // decorative; the greeting below carries the meaning
                modifier = Modifier.size(180.dp),
            )
            Text("नमस्ते!", style = SaathiType.greeting, color = colors.saffronInk)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("लॉग-इन करें", style = SaathiType.title, color = colors.ink)
                Text("Log in", style = SaathiType.helper, color = colors.inkMuted)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "यह आम तौर पर घर का कोई सदस्य एक बार करता है।",
                    style = SaathiType.body,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                )
                Text(
                    "Usually a family member does this once.",
                    style = SaathiType.helper,
                    color = colors.inkMuted,
                    textAlign = TextAlign.Center,
                )
            }

            SaathiField(
                value = state.email,
                onValueChange = onEmailChange,
                label = "ईमेल · Email",
                error = state.emailError,
                enabled = !state.loading,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onNext = { focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }),
                modifier = Modifier.semantics { contentType = ContentType.Username + ContentType.EmailAddress },
            )

            SaathiField(
                value = state.password,
                onValueChange = onPasswordChange,
                label = "पासवर्ड · Password",
                error = state.passwordError,
                enabled = !state.loading,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onDone = {
                    focus.clearFocus()
                    onSubmit()
                }),
                visualTransformation = if (state.passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    TextButton(
                        onClick = onTogglePasswordVisible,
                        modifier = Modifier.heightIn(min = SaathiSize.tapMin),
                    ) {
                        Text(
                            if (state.passwordVisible) "छिपाएँ" else "दिखाएँ",
                            style = SaathiType.label,
                            color = colors.saffronInk,
                        )
                    }
                },
                modifier = Modifier.semantics { contentType = ContentType.Password },
            )

            state.formError?.let { ProblemCard(native = it.hindi, echo = it.english) }

            PrimaryButton(
                text = if (state.loading) "रुकिए…" else "लॉग-इन करें",
                loading = state.loading,
                onClick = {
                    focus.clearFocus()
                    onSubmit()
                },
            )

            BilingualText(
                native = "पासवर्ड भूल गए? Saathi टीम से संपर्क करें।",
                echo = "Forgot the password? Contact the Saathi team.",
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SaathiField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    error: LoginMessage?,
    enabled: Boolean,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalSaathiColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().heightIn(min = SaathiSize.tapMin),
        enabled = enabled,
        singleLine = true,
        textStyle = SaathiType.body,
        label = { Text(label, style = SaathiType.helper) },
        isError = error != null,
        supportingText = error?.let { { Text("${it.hindi}  ${it.english}", style = SaathiType.helper) } },
        trailingIcon = trailing,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = RoundedCornerShape(SaathiSize.radiusMd),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.ink,
            unfocusedTextColor = colors.ink,
            focusedContainerColor = colors.surface,
            unfocusedContainerColor = colors.surface,
            disabledContainerColor = colors.surface,
            errorContainerColor = colors.surface,
            focusedBorderColor = colors.saffronInk,
            unfocusedBorderColor = colors.line,
            errorBorderColor = colors.clay,
            focusedLabelColor = colors.saffronInk,
            unfocusedLabelColor = colors.inkMuted,
            errorLabelColor = colors.clay,
            errorSupportingTextColor = colors.clay,
            cursorColor = colors.ink,
        ),
    )
}

@Preview(showBackground = true, heightDp = 1000)
@Composable
private fun LoginScreenPreview() {
    SaathiTheme {
        LoginScreen(
            state = LoginUiState(email = "kamla@example.com", formError = LoginMessage.INVALID_CREDENTIALS),
            onEmailChange = {}, onPasswordChange = {}, onTogglePasswordVisible = {}, onSubmit = {},
        )
    }
}
