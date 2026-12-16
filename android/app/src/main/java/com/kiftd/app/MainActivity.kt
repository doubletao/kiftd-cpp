package com.kiftd.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.SessionStore
import com.kiftd.app.ui.BrowseScreen
import com.kiftd.app.ui.LoginScreen
import com.kiftd.app.ui.theme.KiftdTheme
import kotlinx.coroutines.launch

sealed interface SessionState {
    data object Checking : SessionState
    data object LoggedOut : SessionState
    data object LoggedIn : SessionState
}

class MainViewModel(private val api: ApiClient, private val session: SessionStore) : ViewModel() {
    var state by mutableStateOf<SessionState>(SessionState.Checking)
        private set

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            if (!session.hasSession) {
                state = SessionState.LoggedOut
                return@launch
            }
            state = try {
                api.me()
                SessionState.LoggedIn
            } catch (e: Exception) {
                // Offline with a stored cookie: enter optimistically so cached content stays reachable
                if (e.message == "not logged in") SessionState.LoggedOut else SessionState.LoggedIn
            }
        }
    }

    fun onLoggedIn() {
        state = SessionState.LoggedIn
    }

    fun onLogout() {
        viewModelScope.launch {
            api.logout()
            state = SessionState.LoggedOut
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as KiftdApp
        setContent {
            KiftdTheme {
                val vm: MainViewModel = viewModelFactory {
                    MainViewModel(app.api, app.session)
                }
                when (vm.state) {
                    SessionState.Checking -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        CircularProgressIndicator()
                    }

                    SessionState.LoggedOut -> LoginScreen(
                        api = app.api,
                        session = app.session,
                        onLoggedIn = vm::onLoggedIn
                    )

                    SessionState.LoggedIn -> BrowseScreen(
                        api = app.api,
                        onLogout = vm::onLogout
                    )
                }
            }
        }
    }
}

@Composable
private fun viewModelFactory(create: () -> MainViewModel): MainViewModel {
    val factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T
    }
    return androidx.lifecycle.viewmodel.compose.viewModel(factory = factory)
}
