package com.makibaby.sleep.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.ui.screens.AdminSettingsScreen
import com.makibaby.sleep.ui.screens.CameraMonitorScreen
import com.makibaby.sleep.ui.screens.DiagnosticsScreen
import com.makibaby.sleep.ui.screens.PairingScreen
import com.makibaby.sleep.ui.screens.ParentMonitorScreen
import com.makibaby.sleep.ui.screens.SettingsScreen
import com.makibaby.sleep.ui.screens.SleepHistoryScreen
import com.makibaby.sleep.ui.screens.TvMonitorScreen
import com.makibaby.sleep.ui.screens.WelcomeScreen
import com.makibaby.sleep.util.DeviceRole

@Composable
fun MakiBabyNavHost(
    isTvDevice: Boolean,
    onForceDarkSystemBars: (Boolean) -> Unit = {}
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val store = remember { SecureDeviceStore(context) }

    var rememberedRole by remember { mutableStateOf(store.getRegisteredRole()) }
    var activeParentTarget by remember {
        val lastCode = store.getLastActiveRoomCode()
        val saved = store.getPairedDevices().firstOrNull { it.roomCode == lastCode }
            ?: store.getPairedDevices().firstOrNull()
        mutableStateOf<PairedDevice?>(saved)
    }

    val startDestination = remember(isTvDevice) {
        when {
            isTvDevice || rememberedRole == DeviceRole.PARENT_TV -> "tv"
            rememberedRole == DeviceRole.PARENT_MOBILE && activeParentTarget != null -> "parent"
            else -> "welcome"
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: startDestination
    var parentFullscreen by remember { mutableStateOf(false) }

    LaunchedEffect(currentRoute, isTvDevice, parentFullscreen) {
        val forceDark = isTvDevice || currentRoute == "camera" || currentRoute == "tv" ||
            (currentRoute == "parent" && parentFullscreen)
        onForceDarkSystemBars(forceDark)
    }

    NavHost(navController = navController, startDestination = startDestination) {
        composable("welcome") {
            WelcomeScreen(
                hasSavedCamera = activeParentTarget != null,
                rememberedRole = rememberedRole,
                onSelectCamera = {
                    if (isTvDevice || rememberedRole == DeviceRole.PARENT_TV) {
                        navController.navigate("tv")
                    } else {
                        rememberedRole = store.saveRegisteredRole(DeviceRole.CAMERA)
                        navController.navigate("camera")
                    }
                },
                onSelectParent = {
                    if (isTvDevice || rememberedRole == DeviceRole.PARENT_TV) {
                        navController.navigate("tv")
                    } else if (activeParentTarget != null) {
                        rememberedRole = store.saveRegisteredRole(DeviceRole.PARENT_MOBILE)
                        navController.navigate("parent")
                    } else {
                        navController.navigate("pairing")
                    }
                },
                onSelectTvMode = {
                    rememberedRole = store.saveRegisteredRole(DeviceRole.PARENT_TV)
                    navController.navigate("tv")
                },
                onOpenPairing = { navController.navigate("pairing") },
                onOpenHistory = { navController.navigate("history") },
                onOpenSettings = { navController.navigate("settings") }
            )
        }
        composable("pairing") {
            PairingScreen(
                onBack = { navController.popBackStack() },
                onConnectParentToRoom = { device ->
                    rememberedRole = store.saveRegisteredRole(DeviceRole.PARENT_MOBILE)
                    activeParentTarget = device
                    navController.navigate("parent") {
                        popUpTo("welcome")
                    }
                }
            )
        }
        composable("camera") {
            CameraMonitorScreen(onStopCamera = { navController.popBackStack() })
        }
        composable("parent") {
            val target = activeParentTarget
            if (target != null) {
                ParentMonitorScreen(
                    device = target,
                    onFullscreenChange = { parentFullscreen = it },
                    onDisconnect = {
                        parentFullscreen = false
                        navController.popBackStack()
                    },
                    onDeviceRevoked = {
                        parentFullscreen = false
                        activeParentTarget = store.getPairedDevices().firstOrNull()
                        navController.popBackStack("welcome", inclusive = false)
                    }
                )
            }
        }
        composable("tv") {
            TvMonitorScreen(
                isNativeTvLocked = isTvDevice,
                onExit = {
                    if (!isTvDevice) {
                        navController.navigate("welcome") {
                            popUpTo("welcome") { inclusive = true }
                        }
                    }
                }
            )
        }
        composable("history") {
            SleepHistoryScreen(onBack = { navController.popBackStack() })
        }
        composable("settings") {
            SettingsScreen(
                rememberedRole = rememberedRole,
                isTvDevice = isTvDevice,
                onBack = { navController.popBackStack() },
                onOpenAdmin = { navController.navigate("admin") }
            )
        }
        composable("admin") {
            AdminSettingsScreen(
                isTvDevice = isTvDevice,
                onBack = { navController.popBackStack() },
                onOpenDiagnostics = { navController.navigate("diagnostics") },
                onRoleReset = {
                    store.clearRegisteredRole()
                    rememberedRole = store.getRegisteredRole()
                }
            )
        }
        composable("diagnostics") {
            DiagnosticsScreen(
                onBack = { navController.popBackStack() },
                onOpenSettings = { navController.popBackStack() }
            )
        }
    }
}
