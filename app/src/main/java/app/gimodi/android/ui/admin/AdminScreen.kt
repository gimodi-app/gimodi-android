package app.gimodi.android.ui.admin

import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gimodi.android.app
import app.gimodi.android.core.GimodiJson
import app.gimodi.android.core.array
import app.gimodi.android.core.jsonOf
import app.gimodi.android.core.obj
import app.gimodi.android.core.stringList
import app.gimodi.android.session.AdminUser
import app.gimodi.android.session.AuditEntry
import app.gimodi.android.session.BanEntry
import app.gimodi.android.session.PermissionGroup
import app.gimodi.android.session.Permissions
import app.gimodi.android.session.Role
import app.gimodi.android.session.ServerSession
import app.gimodi.android.session.SessionState
import app.gimodi.android.session.TokenEntry
import app.gimodi.android.ui.common.ConfirmDialog
import app.gimodi.android.ui.common.TextInputDialog
import app.gimodi.android.ui.common.formatTimestamp
import app.gimodi.android.ui.server.BanDialog
import app.gimodi.android.ui.theme.parseRoleColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private enum class AdminTab(val label: String, val permission: String) {
    Users("Benutzer", Permissions.SERVER_ADMIN_MENU),
    Roles("Rollen", Permissions.ROLE_MANAGE),
    Bans("Banns", Permissions.BAN_LIST),
    Tokens("Tokens", Permissions.TOKEN_LIST),
    Settings("Einstellungen", Permissions.SERVER_MANAGE_SETTINGS),
    Audit("Protokoll", Permissions.SERVER_ADMIN_MENU),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminScreen(onBack: () -> Unit) {
    val session = app().sessions.active.collectAsStateWithLifecycle().value
    if (session == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val state by session.state.collectAsStateWithLifecycle()
    val tabs = AdminTab.entries.filter { state.has(it.permission) || (it == AdminTab.Tokens && state.has(Permissions.TOKEN_CREATE)) }
    var selected by remember { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val report: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Server-Verwaltung") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (tabs.isEmpty()) {
                Text("Keine Verwaltungsrechte.", modifier = Modifier.padding(16.dp))
                return@Column
            }
            val index = selected.coerceIn(0, tabs.lastIndex)
            PrimaryScrollableTabRow(selectedTabIndex = index) {
                tabs.forEachIndexed { i, tab -> Tab(selected = i == index, onClick = { selected = i }, text = { Text(tab.label) }) }
            }
            when (tabs[index]) {
                AdminTab.Users -> UsersTab(session, state, report)
                AdminTab.Roles -> RolesTab(session, report)
                AdminTab.Bans -> BansTab(session, state, report)
                AdminTab.Tokens -> TokensTab(session, state, report)
                AdminTab.Settings -> SettingsTab(session, state, report)
                AdminTab.Audit -> AuditTab(session, report)
            }
        }
    }
}

/** Loads a list via [type] and decodes the array at [key]; reload by bumping the returned refresh counter. */
@Composable
private fun <T> rememberAdminList(
    session: ServerSession,
    type: String,
    key: String,
    serializer: KSerializer<T>,
    report: (String) -> Unit,
    data: JsonObject = JsonObject(emptyMap()),
): Triple<List<T>?, Boolean, () -> Unit> {
    var items by remember { mutableStateOf<List<T>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        loading = true
        try {
            items = session.request(type, data).data.array(key)?.mapNotNull { runCatching { GimodiJson.decodeFromJsonElement(serializer, it) }.getOrNull() } ?: emptyList()
        } catch (e: Exception) {
            report(e.message ?: "Laden fehlgeschlagen")
        } finally {
            loading = false
        }
    }
    return Triple(items, loading, { refresh++ })
}

@Composable
private fun ListHeader(loading: Boolean, onRefresh: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
        if (loading) CircularProgressIndicator(Modifier.size(20.dp))
        actions()
        IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, contentDescription = "Aktualisieren") }
    }
}

// ------------------------------------------------------------------ users

@Composable
private fun UsersTab(session: ServerSession, state: SessionState, report: (String) -> Unit) {
    val (users, loading, reload) = rememberAdminList(session, "admin:list-users", "users", AdminUser.serializer(), report)
    var selected by remember { mutableStateOf<AdminUser?>(null) }
    var filter by remember { mutableStateOf("") }
    Column {
        ListHeader(loading, reload) {
            OutlinedTextField(value = filter, onValueChange = { filter = it }, placeholder = { Text("Suchen") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        LazyColumn {
            items(users.orEmpty().filter { filter.isBlank() || it.name.contains(filter, true) || it.registeredNicknames.any { n -> n.contains(filter, true) } }, key = { it.userId }) { user ->
                ListItem(
                    headlineContent = { Text(user.nickname ?: user.name, color = parseRoleColor(user.roles.firstOrNull()?.color) ?: MaterialTheme.colorScheme.onSurface) },
                    supportingContent = {
                        Text(
                            listOfNotNull(
                                user.roles.joinToString { it.name }.ifEmpty { null },
                                if (user.online) "online" else user.lastSeenAt?.let { "zuletzt ${formatTimestamp(it)}" },
                                user.registeredNicknames.takeIf { it.size > 1 }?.joinToString(prefix = "Namen: "),
                            ).joinToString(" · "),
                        )
                    },
                    modifier = Modifier.clickable { selected = user },
                )
            }
        }
    }
    selected?.let { user -> UserAdminDialog(session, state, user, report, onChanged = reload, onDismiss = { selected = null }) }
}

@Composable
private fun UserAdminDialog(session: ServerSession, state: SessionState, user: AdminUser, report: (String) -> Unit, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var roles by remember { mutableStateOf<List<Role>>(emptyList()) }
    var current by remember { mutableStateOf(user.roles.map { it.id }.toSet()) }
    var ban by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var addNick by remember { mutableStateOf(false) }
    val canAssign = state.has(Permissions.USER_ASSIGN_ROLE)
    val canBan = state.has(Permissions.USER_BAN)
    LaunchedEffect(user.userId) {
        if (canAssign) {
            runCatching {
                val data = session.request("admin:get-user-roles-by-userid", jsonOf("userId" to user.userId)).data
                roles = data.array("allRoles")?.map { GimodiJson.decodeFromJsonElement(Role.serializer(), it) }?.sortedBy { it.position } ?: emptyList()
            }
        }
    }
    fun act(type: String, data: JsonObject, done: String, close: Boolean = true) {
        scope.launch {
            try {
                session.request(type, data)
                report(done)
                onChanged()
                if (close) onDismiss()
            } catch (e: Exception) {
                report(e.message ?: "Fehler")
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(user.nickname ?: user.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                user.createdAt?.let { Text("Erstellt: ${formatTimestamp(it)}", style = MaterialTheme.typography.bodySmall) }
                if (user.registeredNicknames.isNotEmpty()) {
                    Text("Registrierte Namen", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    user.registeredNicknames.forEach { nick ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(nick, modifier = Modifier.weight(1f))
                            if (canBan && user.registeredNicknames.size > 1) {
                                IconButton(onClick = { act("admin:delete-nickname", jsonOf("userId" to user.userId, "nickname" to nick), "Name entfernt") }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Entfernen")
                                }
                            }
                        }
                    }
                    if (canBan) TextButton(onClick = { addNick = true }) { Text("Namen hinzufügen") }
                }
                if (canAssign && roles.isNotEmpty()) {
                    Text("Rolle", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    roles.forEach { role ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    try {
                                        session.request("admin:assign-role-by-userid", jsonOf("userId" to user.userId, "roleId" to role.id))
                                        current = setOf(role.id)
                                        onChanged()
                                    } catch (e: Exception) {
                                        report(e.message ?: "Fehler")
                                    }
                                }
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = role.id in current, onClick = null)
                            Text(role.name, color = parseRoleColor(role.color) ?: MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
                if (canBan) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    TextButton(onClick = { ban = true }) { Text("Identität bannen", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { delete = true }) { Text("Identität löschen", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
    )
    if (ban) BanDialog(user.nickname ?: user.name, onBan = { reason, seconds ->
        act("admin:ban-user", jsonOf("userId" to user.userId, "reason" to reason, "duration" to seconds), "Gebannt")
    }, onDismiss = { ban = false })
    if (delete) ConfirmDialog(
        "Identität löschen?", "Rollen, Namen und Zuordnungen von ${user.name} werden entfernt. Online-Sitzungen werden getrennt.",
        confirmLabel = "Löschen", destructive = true,
        onConfirm = { act("admin:delete-user", jsonOf("userId" to user.userId), "Gelöscht") }, onDismiss = { delete = false },
    )
    if (addNick) TextInputDialog("Namen registrieren", "Nickname", onConfirm = {
        act("admin:add-nickname", jsonOf("userId" to user.userId, "nickname" to it.trim()), "Name hinzugefügt")
    }, onDismiss = { addNick = false })
}

// ------------------------------------------------------------------ roles

@Composable
private fun RolesTab(session: ServerSession, report: (String) -> Unit) {
    val (roles, loading, reload) = rememberAdminList(session, "role:list", "roles", Role.serializer(), report)
    var editing by remember { mutableStateOf<Role?>(null) }
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sorted = roles.orEmpty().sortedBy { it.position }

    fun reorder(role: Role, delta: Int) {
        val ids = sorted.map { it.id }.toMutableList()
        val i = ids.indexOf(role.id)
        val j = i + delta
        if (i <= 0 || j <= 0 || j > ids.lastIndex) return // admin stays first
        ids.add(j, ids.removeAt(i))
        scope.launch {
            runCatching { session.request("role:reorder", jsonOf("order" to ids)) }.onFailure { report(it.message ?: "Fehler") }
            reload()
        }
    }

    Column {
        ListHeader(loading, reload) { TextButton(onClick = { creating = true }) { Icon(Icons.Default.Add, null); Text("Neue Rolle") } }
        LazyColumn {
            items(sorted, key = { it.id }) { role ->
                ListItem(
                    headlineContent = { Text(role.name, color = parseRoleColor(role.color) ?: MaterialTheme.colorScheme.onSurface) },
                    supportingContent = { Text(listOfNotNull(role.badge?.let { "Abzeichen: $it" }, "${role.permissions.size} Rechte").joinToString(" · ")) },
                    trailingContent = {
                        if (role.id != "admin") Row {
                            IconButton(onClick = { reorder(role, -1) }) { Icon(Icons.Default.ArrowUpward, contentDescription = "Höher") }
                            IconButton(onClick = { reorder(role, +1) }) { Icon(Icons.Default.ArrowDownward, contentDescription = "Tiefer") }
                        }
                    },
                    modifier = Modifier.clickable { editing = role },
                )
            }
        }
    }
    if (creating) {
        TextInputDialog("Neue Rolle", "Name", confirmLabel = "Erstellen", onConfirm = { name ->
            scope.launch {
                runCatching { session.request("role:create", jsonOf("name" to name.trim())) }.onFailure { report(it.message ?: "Fehler") }
                reload()
            }
        }, onDismiss = { creating = false })
    }
    editing?.let { role -> RoleEditDialog(session, role, report, onChanged = reload, onDismiss = { editing = null }) }
}

@Composable
private fun RoleEditDialog(session: ServerSession, role: Role, report: (String) -> Unit, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val builtIn = role.id in setOf("admin", "user", "guest")
    var name by remember { mutableStateOf(role.name) }
    var badge by remember { mutableStateOf(role.badge ?: "") }
    var color by remember { mutableStateOf(role.color ?: "") }
    var permissions by remember { mutableStateOf(role.permissions.toSet()) }
    var groups by remember { mutableStateOf<List<PermissionGroup>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(role.id) {
        runCatching {
            groups = session.request("role:list-permissions").data.array("groups")
                ?.map { GimodiJson.decodeFromJsonElement(PermissionGroup.serializer(), it) } ?: emptyList()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rolle bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, enabled = role.id != "admin" && role.id != "user")
                OutlinedTextField(value = badge, onValueChange = { badge = it }, label = { Text("Abzeichen") }, singleLine = true)
                OutlinedTextField(value = color, onValueChange = { color = it }, label = { Text("Farbe (#rrggbb)") }, singleLine = true)
                if (role.id == "admin") {
                    Text("Admins haben immer alle Rechte.", style = MaterialTheme.typography.bodySmall)
                } else {
                    groups.forEach { group ->
                        Text(group.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                        group.permissions.forEach { perm ->
                            Row(
                                Modifier.fillMaxWidth().clickable { permissions = if (perm.key in permissions) permissions - perm.key else permissions + perm.key },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = perm.key in permissions, onCheckedChange = null)
                                Text(perm.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (!builtIn) TextButton(onClick = { confirmDelete = true }) { Text("Rolle löschen", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    try {
                        val colorValue = color.trim().ifEmpty { null }
                        require(colorValue == null || Regex("^#[0-9a-fA-F]{6}$").matches(colorValue)) { "Farbe muss die Form #rrggbb haben" }
                        session.request("role:update", jsonOf("roleId" to role.id, "name" to name.trim(), "badge" to badge.trim().ifEmpty { null }, "color" to colorValue))
                        if (role.id != "admin" && permissions != role.permissions.toSet()) {
                            session.request("role:set-permissions", jsonOf("roleId" to role.id, "permissions" to permissions.toList()))
                        }
                        onChanged()
                        onDismiss()
                    } catch (e: Exception) {
                        report(e.message ?: "Fehler")
                    }
                }
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
    if (confirmDelete) ConfirmDialog("Rolle löschen?", "„${role.name}“ wird entfernt.", "Löschen", destructive = true, onConfirm = {
        scope.launch {
            runCatching { session.request("role:delete", jsonOf("roleId" to role.id)) }.onFailure { report(it.message ?: "Fehler") }
            onChanged()
            onDismiss()
        }
    }, onDismiss = { confirmDelete = false })
}

// ------------------------------------------------------------------ bans

@Composable
private fun BansTab(session: ServerSession, state: SessionState, report: (String) -> Unit) {
    val (bans, loading, reload) = rememberAdminList(session, "admin:list-bans", "bans", BanEntry.serializer(), report)
    val scope = rememberCoroutineScope()
    Column {
        ListHeader(loading, reload)
        if (bans?.isEmpty() == true) Text("Keine Banns.", modifier = Modifier.padding(16.dp))
        LazyColumn {
            items(bans.orEmpty(), key = { it.id }) { ban ->
                ListItem(
                    headlineContent = { Text(ban.nickname ?: ban.ip ?: ban.user_id ?: "?") },
                    supportingContent = {
                        Text(
                            listOfNotNull(
                                ban.reason,
                                ban.ip?.let { "IP $it" },
                                if (ban.user_id != null) "Identität" else null,
                                ban.expires_at?.let { (if (ban.isExpired) "abgelaufen " else "bis ") + formatTimestamp(it) } ?: "dauerhaft",
                            ).joinToString(" · "),
                        )
                    },
                    trailingContent = {
                        if (state.has(Permissions.BAN_REMOVE)) IconButton(onClick = {
                            scope.launch {
                                runCatching { session.request("admin:remove-ban", jsonOf("banId" to ban.id)) }.onFailure { report(it.message ?: "Fehler") }
                                reload()
                            }
                        }) { Icon(Icons.Default.Delete, contentDescription = "Aufheben") }
                    },
                )
            }
        }
    }
}

// ------------------------------------------------------------------ tokens

@Composable
private fun TokensTab(session: ServerSession, state: SessionState, report: (String) -> Unit) {
    val canList = state.has(Permissions.TOKEN_LIST)
    var tokens by remember { mutableStateOf<List<TokenEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var create by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    LaunchedEffect(refresh) {
        if (!canList) return@LaunchedEffect
        loading = true
        runCatching {
            tokens = session.request("token:list").data.array("tokens")?.map { GimodiJson.decodeFromJsonElement(TokenEntry.serializer(), it) } ?: emptyList()
        }.onFailure { report(it.message ?: "Fehler") }
        loading = false
    }
    Column {
        ListHeader(loading, { refresh++ }) {
            if (state.has(Permissions.TOKEN_CREATE)) TextButton(onClick = { create = true }) { Icon(Icons.Default.Add, null); Text("Token erstellen") }
        }
        Text(
            "Tokens vergeben beim Einlösen eine Rolle – etwa um einen weiteren Admin einzurichten.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyColumn {
            items(tokens, key = { it.token }) { token ->
                ListItem(
                    headlineContent = { Text(token.token, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) },
                    supportingContent = { Text("Rolle ${token.role}" + (token.expires_at?.let { " · gültig bis ${formatTimestamp(it)}" } ?: "")) },
                    trailingContent = {
                        Row {
                            IconButton(onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Token", token.token))) } }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Kopieren")
                            }
                            if (state.has(Permissions.TOKEN_DELETE)) IconButton(onClick = {
                                scope.launch {
                                    runCatching { session.request("token:delete", jsonOf("token" to token.token)) }.onFailure { report(it.message ?: "Fehler") }
                                    refresh++
                                }
                            }) { Icon(Icons.Default.Delete, contentDescription = "Löschen") }
                        }
                    },
                )
            }
        }
    }
    if (create) CreateTokenDialog(session, state, report, onCreated = { created = it; refresh++ }, onDismiss = { create = false })
    created?.let { token ->
        AlertDialog(
            onDismissRequest = { created = null },
            title = { Text("Token erstellt") },
            text = { Text(token, fontFamily = FontFamily.Monospace) },
            confirmButton = {
                TextButton(onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Token", token))) }; created = null }) { Text("Kopieren") }
            },
        )
    }
}

@Composable
private fun CreateTokenDialog(session: ServerSession, state: SessionState, report: (String) -> Unit, onCreated: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var roles by remember { mutableStateOf(listOf(Role("admin", "Admin"), Role("user", "User"))) }
    var role by remember { mutableStateOf("admin") }
    var hours by remember { mutableStateOf("24") }
    LaunchedEffect(Unit) {
        if (state.has(Permissions.ROLE_MANAGE)) runCatching {
            roles = session.request("role:list").data.array("roles")?.map { GimodiJson.decodeFromJsonElement(Role.serializer(), it) }?.sortedBy { it.position } ?: roles
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Token erstellen") },
        text = {
            Column {
                roles.forEach { r ->
                    Row(Modifier.fillMaxWidth().clickable { role = r.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = role == r.id, onClick = { role = r.id })
                        Text(r.name)
                    }
                }
                OutlinedTextField(
                    value = hours, onValueChange = { hours = it.filter(Char::isDigit) }, label = { Text("Gültig (Stunden)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    try {
                        val ms = (hours.toLongOrNull() ?: 24L).coerceAtLeast(1) * 3_600_000L
                        val reply = session.request("token:create", jsonOf("role" to role, "expiresIn" to ms))
                        (reply.data["token"] as? JsonPrimitive)?.content?.let(onCreated)
                        onDismiss()
                    } catch (e: Exception) {
                        report(e.message ?: "Fehler")
                    }
                }
            }) { Text("Erstellen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

// ------------------------------------------------------------------ settings

private data class SettingField(val key: String, val label: String, val kind: Kind) {
    enum class Kind { Text, Password, Number, Bool, MegaBytes }
}

private val SETTING_FIELDS = listOf(
    SettingField("name", "Servername", SettingField.Kind.Text),
    SettingField("password", "Server-Passwort (leer = keins)", SettingField.Kind.Password),
    SettingField("maxClients", "Max. Nutzer", SettingField.Kind.Number),
    SettingField("maxConnectionsPerIp", "Max. Verbindungen pro IP", SettingField.Kind.Number),
    SettingField("chat.persistMessages", "Nachrichten speichern", SettingField.Kind.Bool),
    SettingField("chat.tempChannelDeleteDelay", "Temporäre Kanäle löschen nach (Sekunden)", SettingField.Kind.Number),
    SettingField("files.maxFileSize", "Max. Dateigröße (MB)", SettingField.Kind.MegaBytes),
    SettingField("files.publicUrl", "Öffentliche Datei-URL", SettingField.Kind.Text),
    SettingField("media.announcedIp", "Öffentliche Media-IP (Neustart nötig)", SettingField.Kind.Text),
    SettingField("auth.strict", "Identitätsnachweis erzwingen", SettingField.Kind.Bool),
    SettingField("generateAdminToken", "Admin-Token bei jedem Start", SettingField.Kind.Bool),
)

private fun JsonObject.at(path: String): JsonElement? =
    path.split('.').fold(this as JsonElement?) { acc, part -> (acc as? JsonObject)?.get(part) }

private fun nested(path: String, value: Any?): Map<String, Any?> {
    val parts = path.split('.')
    return parts.dropLast(1).foldRight(mapOf(parts.last() to value)) { part, acc -> mapOf(part to acc) }
}

private fun deepMerge(a: Map<String, Any?>, b: Map<String, Any?>): Map<String, Any?> = (a.keys + b.keys).associateWith { key ->
    val x = a[key]
    val y = b[key]
    @Suppress("UNCHECKED_CAST")
    if (x is Map<*, *> && y is Map<*, *>) deepMerge(x as Map<String, Any?>, y as Map<String, Any?>) else if (b.containsKey(key)) y else x
}

@Composable
private fun SettingsTab(session: ServerSession, state: SessionState, report: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var settings by remember { mutableStateOf<JsonObject?>(null) }
    var locked by remember { mutableStateOf<Set<String>>(emptySet()) }
    val values = remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var defaultChannel by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(refresh) {
        try {
            val data = session.request("server:get-settings").data
            val s = data.obj("settings") ?: JsonObject(emptyMap())
            settings = s
            locked = data.stringList("envLockedKeys").toSet()
            values.value = SETTING_FIELDS.associate { field ->
                val raw = (s.at(field.key) as? JsonPrimitive)?.takeIf { it !is JsonNull }
                field.key to when (field.kind) {
                    SettingField.Kind.Bool -> (raw?.booleanOrNull ?: false).toString()
                    SettingField.Kind.MegaBytes -> raw?.longOrNull?.let { (it / 1024 / 1024).toString() } ?: ""
                    else -> raw?.contentOrNull ?: ""
                }
            }
            defaultChannel = (s.at("defaultChannelId") as? JsonPrimitive)?.contentOrNull
        } catch (e: Exception) {
            report(e.message ?: "Einstellungen konnten nicht geladen werden")
        }
    }

    val iconPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val type = context.contentResolver.getType(uri) ?: "image/png"
                val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } } ?: error("Datei nicht lesbar")
                require(bytes.size <= 2 * 1024 * 1024) { "Icon zu groß (max. 2 MB)" }
                iconRequest(session, "POST", bytes, type)
                report("Icon aktualisiert")
            } catch (e: Exception) {
                report(e.message ?: "Upload fehlgeschlagen")
            }
        }
    }

    val current = settings
    if (current == null) {
        CircularProgressIndicator(Modifier.padding(24.dp))
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SETTING_FIELDS.forEach { field ->
            if (field.key == "auth.strict" && current.at("auth") == null) return@forEach
            val isLocked = field.key in locked
            val value = values.value[field.key] ?: ""
            when (field.kind) {
                SettingField.Kind.Bool -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(field.label + if (isLocked) " (per Umgebungsvariable gesetzt)" else "", modifier = Modifier.weight(1f))
                    Switch(checked = value == "true", enabled = !isLocked, onCheckedChange = { values.value = values.value + (field.key to it.toString()) })
                }
                else -> OutlinedTextField(
                    value = value,
                    onValueChange = { v ->
                        val clean = if (field.kind == SettingField.Kind.Number || field.kind == SettingField.Kind.MegaBytes) v.filter(Char::isDigit) else v
                        values.value = values.value + (field.key to clean)
                    },
                    label = { Text(field.label) },
                    supportingText = if (isLocked) ({ Text("Per Umgebungsvariable gesetzt") }) else null,
                    enabled = !isLocked,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (field.kind == SettingField.Kind.Number || field.kind == SettingField.Kind.MegaBytes) KeyboardType.Number else KeyboardType.Text,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Text("Standardkanal", style = MaterialTheme.typography.titleSmall)
        state.channels.values.filter { it.isJoinable }.sortedBy { it.sortOrder }.forEach { ch ->
            Row(Modifier.fillMaxWidth().clickable { defaultChannel = ch.id }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = (defaultChannel ?: state.channels.values.firstOrNull { it.isDefault }?.id) == ch.id, onClick = { defaultChannel = ch.id })
                Text(ch.name)
            }
        }
        Button(onClick = {
            scope.launch {
                try {
                    var update: Map<String, Any?> = emptyMap()
                    SETTING_FIELDS.forEach { field ->
                        if (field.key in locked) return@forEach
                        if (field.key == "auth.strict" && current.at("auth") == null) return@forEach
                        val text = values.value[field.key] ?: return@forEach
                        val value: Any? = when (field.kind) {
                            SettingField.Kind.Bool -> text == "true"
                            SettingField.Kind.Number -> text.toLongOrNull()
                            SettingField.Kind.MegaBytes -> text.toLongOrNull()?.let { it * 1024 * 1024 }
                            else -> text.trim().ifEmpty { null }
                        }
                        update = deepMerge(update, nested(field.key, value))
                    }
                    defaultChannel?.let { update = update + ("defaultChannelId" to it) }
                    session.request("server:set-settings", jsonOf("settings" to update))
                    report("Gespeichert. Manche Änderungen greifen erst nach einem Neustart.")
                    refresh++
                } catch (e: Exception) {
                    report(e.message ?: "Speichern fehlgeschlagen")
                }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Speichern") }
        HorizontalDivider()
        Text("Server-Icon", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { iconPicker.launch("image/*") }) { Text("Icon hochladen") }
            if (state.iconHash != null) OutlinedButton(onClick = {
                scope.launch {
                    runCatching { iconRequest(session, "DELETE", null, null) }
                        .onSuccess { report("Icon entfernt") }.onFailure { report(it.message ?: "Fehler") }
                }
            }) { Text("Icon entfernen") }
        }
        Spacer(Modifier.size(32.dp))
    }
}

private suspend fun iconRequest(session: ServerSession, method: String, body: ByteArray?, type: String?) {
    val auth = session.uploadAuthHeaders("icon")
    val request = Request.Builder().url("${session.address.httpBase}/icon")
        .apply { auth.forEach { (k, v) -> header(k, v) } }
        .method(method, body?.toRequestBody(type?.toMediaTypeOrNull()))
        .build()
    withContext(Dispatchers.IO) {
        session.httpClient.newCall(request).execute().use { if (!it.isSuccessful) error("HTTP ${it.code}") }
    }
}

// ------------------------------------------------------------------ audit log

@Composable
private fun AuditTab(session: ServerSession, report: (String) -> Unit) {
    val (entries, loading, reload) = rememberAdminList(session, "admin:audit-log", "logs", AuditEntry.serializer(), report, jsonOf("limit" to 200))
    Column {
        ListHeader(loading, reload)
        LazyColumn {
            items(entries.orEmpty(), key = { it.id }) { entry ->
                ListItem(
                    headlineContent = { Text(listOfNotNull(entry.actor_nickname, entry.action, entry.target_nickname).joinToString(" → ")) },
                    supportingContent = { Text(listOfNotNull(entry.details?.takeIf { it.isNotBlank() }, formatTimestamp(entry.created_at)).joinToString(" · ")) },
                )
            }
        }
    }
}
