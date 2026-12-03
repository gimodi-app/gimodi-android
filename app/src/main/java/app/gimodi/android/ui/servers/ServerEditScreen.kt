package app.gimodi.android.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.gimodi.android.app
import app.gimodi.android.data.SavedServer
import app.gimodi.android.net.ServerAddress

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditScreen(serverId: String?, onDone: () -> Unit) {
    val app = app()
    val existing = remember(serverId) { serverId?.let { app.serverStore.get(it) } }
    var address by remember { mutableStateOf(existing?.address ?: "") }
    var nickname by remember { mutableStateOf(existing?.nickname ?: app.identityStore.identity.value?.name ?: "") }
    var password by remember { mutableStateOf(existing?.password ?: "") }
    var label by remember { mutableStateOf(existing?.label ?: "") }
    var error by remember { mutableStateOf<String?>(null) }

    fun save() {
        val parsed = try {
            ServerAddress.parse(address)
        } catch (e: IllegalArgumentException) {
            error = e.message
            return
        }
        val nick = nickname.trim()
        if (nick.isEmpty() || nick.length > 32) {
            error = "Der Nickname muss 1–32 Zeichen lang sein"
            return
        }
        val addressChanged = existing != null && ServerAddress.parse(existing.address) != parsed
        val base = (existing ?: SavedServer(address = parsed.authority, nickname = nick)).copy(
            address = parsed.authority,
            nickname = nick,
            label = label.trim().ifEmpty { null },
            certificateSha256 = if (addressChanged) null else existing?.certificateSha256,
        )
        app.serverStore.upsert(app.serverStore.withPassword(base, password))
        if (existing != null && app.sessions.active.value?.serverId == existing.id) app.sessions.closeActive()
        onDone()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) "Server hinzufügen" else "Server bearbeiten") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = address, onValueChange = { address = it; error = null },
                label = { Text("Adresse") }, placeholder = { Text("chat.example.com:6833") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                value = nickname, onValueChange = { nickname = it; error = null },
                label = { Text("Nickname") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password, onValueChange = { password = it },
                label = { Text("Server-Passwort (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            OutlinedTextField(
                value = label, onValueChange = { label = it },
                label = { Text("Anzeigename (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            existing?.certificateSha256?.let { pin ->
                Text("Vertrautes Zertifikat (SHA-256):", style = MaterialTheme.typography.labelMedium)
                Text(pin, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { app.serverStore.update(existing.id) { it.copy(certificateSha256 = null) } }) {
                    Text("Zertifikat vergessen")
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = ::save, modifier = Modifier.fillMaxWidth()) { Text("Speichern") }
        }
    }
}
