package com.kiftd.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.SessionStore
import com.kiftd.app.util.Logger
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(api: ApiClient, session: SessionStore, onLoggedIn: () -> Unit) {
    var server by rememberSaveable { mutableStateOf(session.serverUrl) }
    var username by rememberSaveable { mutableStateOf(session.username) }
    var password by rememberSaveable { mutableStateOf(session.loadPassword() ?: "") }
    var remember by rememberSaveable { mutableStateOf(session.rememberPassword) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun submit() {
        val normalized = SessionStore.normalizeServer(server)
        if (normalized.isEmpty() || username.isBlank() || password.isEmpty()) {
            error = "Please fill in all fields"
            return
        }
        loading = true
        error = null
        scope.launch {
            try {
                session.serverUrl = normalized
                Logger.i("Login", "login user=${username.trim()} server=$normalized")
                val err = api.login(username.trim(), SessionStore.sha256Hex(password))
                if (err != null) {
                    Logger.e("Login", "login failed: $err")
                    error = err
                    loading = false
                } else {
                    if (remember) {
                        session.saveCredentials(username.trim(), password)
                    } else {
                        session.clearCredentials()
                    }
                    Logger.i("Login", "login ok remember=$remember")
                    password = ""
                    onLoggedIn()
                }
            } catch (e: Exception) {
                Logger.e("Login", "login exception", e)
                error = e.message ?: "login failed"
                loading = false
            }
        }
    }

    Box(Modifier.fillMaxSize(), Alignment.Center) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("kiftd", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("Server URL") },
                singleLine = true,
                enabled = !loading,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("Username") },
                singleLine = true,
                enabled = !loading,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                singleLine = true,
                enabled = !loading,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = remember, onCheckedChange = { remember = it }, enabled = !loading)
                Text("Remember password", style = MaterialTheme.typography.bodyMedium)
            }
            if (error != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    error ?: "",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { submit() },
                enabled = !loading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text("Sign in")
                }
            }
        }
    }
}
