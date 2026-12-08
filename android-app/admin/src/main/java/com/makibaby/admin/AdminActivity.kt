package com.makibaby.admin

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.makibaby.admin.data.AdminStore
import com.makibaby.admin.ui.screens.AdminDashboardScreen
import com.makibaby.admin.ui.screens.AdminDeviceMonitorScreen
import com.makibaby.admin.ui.screens.AdminLoginScreen
import com.makibaby.sleep.data.remote.BackendConfigClient
import com.makibaby.sleep.ui.theme.MakiBabySleepTheme
import java.net.URLDecoder
import java.net.URLEncoder

class AdminActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MakiBabySleepTheme {
                MakiBabyAdminApp()
            }
        }
    }
}

@Composable
private fun MakiBabyAdminApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember { AdminStore(context) }
    val navController = rememberNavController()
    var initialRoute by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val token = store.getToken()
        if (token.isBlank()) {
            initialRoute = "login"
        } else {
            val res = BackendConfigClient.adminValidateSession(store.resolveBaseUrl(), token)
            if (res.isSuccess) {
                initialRoute = "dashboard"
            } else {
                val err = res.exceptionOrNull()
                val isNetworkWakeError = err is java.io.IOException ||
                    (err?.message?.contains("timeout", ignoreCase = true) == true)
                if (isNetworkWakeError) {
                    initialRoute = "dashboard"
                } else {
                    store.clearSession()
                    initialRoute = "login"
                }
            }
        }
    }

    val start = initialRoute
    if (start == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    NavHost(navController = navController, startDestination = start) {
        composable("login") {
            AdminLoginScreen(
                onAuthenticated = {
                    navController.navigate("dashboard") {
                        popUpTo("login") { inclusive = true }
                    }
                }
            )
        }

        composable("dashboard") {
            AdminDashboardScreen(
                onOpenDeviceMonitor = { deviceId ->
                    val enc = URLEncoder.encode(deviceId, "UTF-8")
                    navController.navigate("monitor/$enc")
                },
                onSessionExpiredOrLoggedOut = {
                    navController.navigate("login") {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        composable(
            route = "monitor/{deviceId}",
            arguments = listOf(navArgument("deviceId") { type = NavType.StringType })
        ) { backStackEntry ->
            val encId = backStackEntry.arguments?.getString("deviceId").orEmpty()
            val decodedId = remember(encId) { runCatching { URLDecoder.decode(encId, "UTF-8") }.getOrDefault(encId) }
            AdminDeviceMonitorScreen(
                deviceId = decodedId,
                onBack = { navController.popBackStack() },
                onSessionRevoked = {
                    navController.navigate("login") {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }
    }
}
