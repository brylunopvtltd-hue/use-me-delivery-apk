package lk.useme.superapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class PasswordRecoveryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val recoveryToken = AuthRepository.recoveryTokenFrom(intent.data)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var password by remember { mutableStateOf("") }
                    var confirm by remember { mutableStateOf("") }
                    var message by remember {
                        mutableStateOf(
                            if (recoveryToken == null) "This reset link is invalid or expired. Request a new password reset email."
                            else "Choose a new password for your USE ME account."
                        )
                    }
                    var loading by remember { mutableStateOf(false) }
                    var complete by remember { mutableStateOf(false) }
                    val scope = rememberCoroutineScope()
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("USE ME", style = MaterialTheme.typography.headlineLarge)
                        Spacer(Modifier.height(12.dp))
                        Text("Reset password", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(16.dp))
                        if (!complete && recoveryToken != null) {
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("New password (minimum 8 characters)") },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                singleLine = true,
                                enabled = !loading
                            )
                            Spacer(Modifier.height(12.dp))
                            OutlinedTextField(
                                value = confirm,
                                onValueChange = { confirm = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Confirm new password") },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                singleLine = true,
                                enabled = !loading
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    if (password != confirm) {
                                        message = "The passwords do not match."
                                    } else {
                                        loading = true
                                        message = ""
                                        scope.launch {
                                            try {
                                                AuthRepository.updatePassword(recoveryToken, password)
                                                complete = true
                                                password = ""
                                                confirm = ""
                                                message = "Password updated successfully. Return to USE ME and sign in with your new password."
                                            } catch (error: Exception) {
                                                message = error.message ?: "Unable to update the password."
                                            } finally {
                                                loading = false
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !loading && password.length >= 8 && confirm.isNotBlank()
                            ) {
                                if (loading) CircularProgressIndicator()
                                else Text("Update password")
                            }
                        }
                        Text(message, style = MaterialTheme.typography.bodyMedium)
                        if (complete) {
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) {
                                Text("Return to sign in")
                            }
                        }
                    }
                }
            }
        }
    }
}
