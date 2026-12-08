package com.makibaby.admin.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.makibaby.admin.data.AdminStore
import com.makibaby.sleep.data.remote.AdminPinStatus
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.ui.theme.MakiTheme
import kotlinx.coroutines.launch

@Composable
fun AdminLoginScreen(
    onAuthenticated: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AdminStore(context) }
    val colors = MakiTheme.colors

    var baseUrl by remember { mutableStateOf(store.resolveBaseUrl()) }
    var serverStatus by remember { mutableStateOf<AdminPinStatus?>(null) }
    var checkingServer by remember { mutableStateOf(true) }
    var username by remember { mutableStateOf(store.getUsername()) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showServerDialog by remember { mutableStateOf(false) }

    fun refreshServerStatus() {
        scope.launch {
            checkingServer = true
            errorMessage = null
            val status = BackendConfigClient.getAdminStatus(baseUrl)
            serverStatus = status
            if (status == null) {
                errorMessage = "Server trenutno ne odgovara. Sačekajte par sekundi (Render buđenje) i pokušajte ponovo."
            }
            checkingServer = false
        }
    }

    LaunchedEffect(baseUrl) {
        refreshServerStatus()
    }

    val isClaimMode = serverStatus?.pinConfigured == false

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.heroBackgroundBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(onClick = { showServerDialog = true }) {
                    Icon(
                        Icons.Rounded.Settings,
                        contentDescription = "Podešavanje servera",
                        tint = colors.textPrimary
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(72.dp)
                    .background(colors.accentSoft, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.AdminPanelSettings,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(38.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "MakiBaby Admin",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isClaimMode) {
                    "Prvo podešavanje administratorskog pristupa za centralno upravljanje uređajima."
                } else {
                    "Prijavite se za centralni nadzor registrovanih MakiBaby Sleep uređaja."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(22.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                border = BorderStroke(1.dp, colors.cardBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (checkingServer) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                text = "Provera stanja servera...",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Korisničko ime") },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(if (isClaimMode) "Nova lozinka (min. 6 karaktera)" else "Administratorska lozinka") },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = "Prikaži lozinku"
                                )
                            }
                        },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = if (isClaimMode) ImeAction.Next else ImeAction.Done
                        )
                    )

                    if (isClaimMode) {
                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = { confirmPassword = it },
                            label = { Text("Potvrdite lozinku") },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            )
                        )
                    }

                    errorMessage?.let { err ->
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                            border = BorderStroke(1.dp, colors.statusError)
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.statusError,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Button(
                        enabled = !isSubmitting && !checkingServer,
                        onClick = {
                            val trimmedUser = username.trim().ifBlank { "admin" }
                            if (password.length < 6) {
                                errorMessage = "Lozinka mora imati najmanje 6 karaktera."
                                return@Button
                            }
                            if (isClaimMode && password != confirmPassword) {
                                errorMessage = "Lozinke se ne poklapaju."
                                return@Button
                            }
                            scope.launch {
                                isSubmitting = true
                                errorMessage = null
                                val res = BackendConfigClient.adminAuthenticate(
                                    baseUrl = baseUrl,
                                    username = trimmedUser,
                                    password = password,
                                    claim = isClaimMode
                                )
                                res.onSuccess { session ->
                                    store.saveSession(session)
                                    onAuthenticated()
                                }.onFailure { err ->
                                    errorMessage = err.message ?: "Prijava nije uspela."
                                }
                                isSubmitting = false
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.buttonPrimaryBg,
                            contentColor = colors.buttonPrimaryFg
                        )
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.buttonPrimaryFg
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = if (isClaimMode) "Postavi admin nalog i uđi" else "Prijavi se",
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (serverStatus == null && !checkingServer) {
                        OutlinedButton(
                            onClick = { refreshServerStatus() },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Ponovo proveri server")
                        }
                    }
                }
            }
        }
    }

    if (showServerDialog) {
        var draftUrl by remember { mutableStateOf(store.getBackendUrlOverride().ifBlank { store.resolveBaseUrl() }) }
        AlertDialog(
            onDismissRequest = { showServerDialog = false },
            containerColor = colors.cardSurface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Adresa MakiBaby servera") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Podrazumevani server: https://makibaby-sleep-signaling.onrender.com",
                        style = MaterialTheme.typography.labelMedium
                    )
                    OutlinedTextField(
                        value = draftUrl,
                        onValueChange = { draftUrl = it },
                        label = { Text("HTTPS URL servera") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    store.setBackendUrlOverride(draftUrl)
                    baseUrl = store.resolveBaseUrl()
                    showServerDialog = false
                }) {
                    Text("Sačuvaj", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showServerDialog = false }) {
                    Text("Otkaži")
                }
            }
        )
    }
}
