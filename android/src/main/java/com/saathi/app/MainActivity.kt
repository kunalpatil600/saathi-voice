package com.saathi.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.saathi.app.ui.home.HomeRoute
import com.saathi.app.ui.home.HomeViewModel
import com.saathi.app.ui.login.LoginRoute
import com.saathi.app.ui.login.LoginViewModel
import com.saathi.app.ui.theme.SaathiTheme
import com.saathi.app.voice.MayaVoiceService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as SaathiApp).container
        val auth = container.authRepository
        setContent {
            SaathiTheme {
                val session by auth.session.collectAsStateWithLifecycle()
                val current = session
                if (current == null) {
                    // Signed out (or the session expired): Maya must not keep listening in the background.
                    LaunchedEffect(Unit) { MayaVoiceService.stop(this@MainActivity) }
                    LoginRoute(viewModel(factory = LoginViewModel.factory(auth)))
                } else {
                    // The voice loop is app-wide (it runs in the background); sign-out clears it.
                    HomeRoute(
                        session = current,
                        viewModel = viewModel(key = "home", factory = HomeViewModel.factory(container, this@MainActivity)),
                        onLogout = container::signOut,
                    )
                }
            }
        }
    }
}
