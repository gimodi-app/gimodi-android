package app.gimodi.android.ui.identity

import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gimodi.android.app
import app.gimodi.android.ui.common.ConfirmDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentityScreen(onBack: () -> Unit) {
    val app = app()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val identity by app.identityStore.identity.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmReplace by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun run(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            try {
                block()
            } catch (e: Exception) {
                snackbar.showSnackbar(e.message ?: "Fehler")
            } finally {
                busy = false
            }
        }
    }

    fun identityChanged() {
        // Reconnect so servers see the new key.
        app.sessions.closeActive()
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        run {
            val json = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("Datei nicht lesbar")
            }
            app.identityStore.import(json)
            identityChanged()
            snackbar.showSnackbar("Identität importiert")
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        run {
            val json = app.identityStore.export()
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } ?: error("Datei nicht schreibbar")
            }
            snackbar.showSnackbar("Identität exportiert")
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Identität") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Deine Identität ist ein OpenPGP-Schlüsselpaar. Server erkennen dich daran wieder, und deine Rollen hängen daran. " +
                    "Beim Verbinden beweist die App mit einer Signatur, dass der Schlüssel dir gehört.",
                style = MaterialTheme.typography.bodyMedium,
            )
            val current = identity
            if (current != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(current.name, style = MaterialTheme.typography.titleLarge)
                        Text("Fingerprint", style = MaterialTheme.typography.labelMedium)
                        Text(current.fingerprint.chunked(4).joinToString(" "), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Fingerprint", current.fingerprint))) }
                        }) { Text("Fingerprint kopieren") }
                    }
                }
                OutlinedButton(onClick = { exportLauncher.launch("${current.name.replace(Regex("[^A-Za-z0-9_-]"), "_")}.gimodi-identity") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Exportieren (für Desktop oder Backup)")
                }
                Text(
                    "Die exportierte Datei enthält deinen privaten Schlüssel unverschlüsselt. Bewahre sie sicher auf.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                HorizontalDivider()
                OutlinedButton(onClick = { confirmReplace = { importLauncher.launch(arrayOf("*/*")) } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Andere Identität importieren")
                }
                OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Identität löschen", color = MaterialTheme.colorScheme.error)
                }
            } else {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("Name") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = name.isNotBlank() && !busy,
                    onClick = { run { app.identityStore.create(name); identityChanged(); snackbar.showSnackbar("Identität erstellt") } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Neue Identität erstellen") }
                OutlinedButton(enabled = !busy, onClick = { importLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Vom Desktop importieren (.gimodi-identity)")
                }
            }
            if (busy) CircularProgressIndicator()
        }
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = "Identität löschen?",
            text = "Ohne Export ist der Schlüssel unwiederbringlich verloren. Rollen auf Servern hängen an diesem Schlüssel.",
            confirmLabel = "Löschen",
            destructive = true,
            onConfirm = { app.identityStore.delete(); identityChanged() },
            onDismiss = { confirmDelete = false },
        )
    }
    confirmReplace?.let { action ->
        ConfirmDialog(
            title = "Identität ersetzen?",
            text = "Die aktuelle Identität wird überschrieben. Exportiere sie vorher, wenn du sie behalten willst.",
            confirmLabel = "Weiter",
            destructive = true,
            onConfirm = action,
            onDismiss = { confirmReplace = null },
        )
    }
}
