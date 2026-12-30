package com.kiftd.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.ProgressStore
import com.kiftd.app.data.ReadProgressStore
import com.kiftd.app.data.SessionStore
import com.kiftd.app.data.SyncClient
import com.kiftd.app.ui.BrowseScreen
import com.kiftd.app.ui.LoginScreen
import com.kiftd.app.ui.theme.KiftdTheme
import com.kiftd.app.util.Logger
import kotlinx.coroutines.launch

sealed interface SessionState {
    data object Checking : SessionState
    data object LoggedOut : SessionState
    data object LoggedIn : SessionState
}

class MainViewModel(
    private val api: ApiClient,
    private val session: SessionStore,
    private val progressStore: ProgressStore,
    private val readStore: ReadProgressStore,
    private val syncClient: SyncClient
) : ViewModel() {
    var state by mutableStateOf<SessionState>(SessionState.Checking)
        private set

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            if (!session.hasSession) {
                Logger.i("Session", "no stored session -> LoggedOut")
                state = SessionState.LoggedOut
                return@launch
            }
            state = try {
                val me = api.me()
                Logger.i("Session", "me ok user=${me.username} role=${me.role} -> LoggedIn")
                SessionState.LoggedIn
            } catch (e: Exception) {
                // Offline with a stored cookie: enter optimistically so cached content stays reachable
                if (e.message == "not logged in") {
                    Logger.i("Session", "cookie rejected -> LoggedOut")
                    SessionState.LoggedOut
                } else {
                    Logger.w("Session", "me failed (${e.message}), entering optimistically")
                    SessionState.LoggedIn
                }
            }
            if (state == SessionState.LoggedIn) pushProgress()
        }
    }

    fun onLoggedIn() {
        Logger.i("Session", "login success -> LoggedIn")
        state = SessionState.LoggedIn
        pushProgress()
    }

    fun pushProgress() {
        viewModelScope.launch {
            try {
                progressStore.syncWithServer(api)
            } catch (e: Exception) {
                Logger.e("Sync", "play progress sync failed", e)
            }
            try {
                readStore.syncWithServer(api)
            } catch (e: Exception) {
                Logger.e("Sync", "read progress sync failed", e)
            }
        }
    }

    fun onLogout() {
        viewModelScope.launch {
            Logger.i("Session", "logout")
            syncClient.leave()
            api.logout()
            state = SessionState.LoggedOut
        }
    }
}

class MainActivity : ComponentActivity() {
    private var mainVm: MainViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as KiftdApp
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MainViewModel(app.api, app.session, app.progressStore, app.readStore, app.syncClient) as T
        }
        val vm = ViewModelProvider(this, factory)[MainViewModel::class.java]
        mainVm = vm
        setContent {
            KiftdTheme {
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

    override fun onStop() {
        super.onStop()
        // Leaving the app (home, task switcher, rotation-free exit): flush
        // progress so the server is updated without waiting for next launch.
        mainVm?.pushProgress()
    }
}
