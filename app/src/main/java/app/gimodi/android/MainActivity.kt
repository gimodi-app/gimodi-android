package app.gimodi.android

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.gimodi.android.ui.admin.AdminScreen
import app.gimodi.android.ui.identity.IdentityScreen
import app.gimodi.android.ui.server.ServerScreen
import app.gimodi.android.ui.servers.ServerEditScreen
import app.gimodi.android.ui.servers.ServerListScreen
import app.gimodi.android.ui.theme.GimodiTheme

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { GimodiTheme { GimodiNavHost() } }
    }

    override fun onStart() {
        super.onStart()
        (application as GimodiApplication).sessions.onForeground()
    }
}

@Composable
fun app(): GimodiApplication = LocalContext.current.applicationContext as GimodiApplication

@Composable
private fun GimodiNavHost() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = "servers") {
        composable("servers") {
            ServerListScreen(
                onOpen = { nav.navigate("server/$it") },
                onAdd = { nav.navigate("edit") },
                onEdit = { nav.navigate("edit?id=$it") },
                onIdentity = { nav.navigate("identity") },
            )
        }
        composable("edit?id={id}", arguments = listOf(navArgument("id") { type = NavType.StringType; nullable = true })) { entry ->
            ServerEditScreen(serverId = entry.arguments?.getString("id"), onDone = { nav.popBackStack() })
        }
        composable("server/{id}") { entry ->
            ServerScreen(
                serverId = entry.arguments?.getString("id")!!,
                onBack = { nav.popBackStack() },
                onAdmin = { nav.navigate("admin") },
                onEditServer = { nav.navigate("edit?id=$it") },
            )
        }
        composable("admin") { AdminScreen(onBack = { nav.popBackStack() }) }
        composable("identity") { IdentityScreen(onBack = { nav.popBackStack() }) }
    }
}
