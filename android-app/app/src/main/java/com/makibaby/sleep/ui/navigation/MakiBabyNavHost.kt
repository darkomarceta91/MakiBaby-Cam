package com.makibaby.sleep.ui.navigation

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.makibaby.sleep.service.DeviceStandbyService
import com.makibaby.sleep.ui.components.PermissionRequiredDialog
import com.makibaby.sleep.ui.components.hasAllPermissions
import com.makibaby.sleep.ui.components.isAnyPermissionPermanentlyDenied
import com.makibaby.sleep.ui.components.openAppSettings
import com.makibaby.sleep.ui.screens.AdminSettingsScreen
import com.makibaby.sleep.ui.screens.CameraMonitorScreen
import com.makibaby.sleep.ui.screens.CentralConsentScreen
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
    var savedRooms by remember { mutableStateOf(store.getPairedDevices()) }
    var activeParentTarget by remember {
        val lastName = store.getLastActiveRoomName()
        val lastId = store.getLastActiveRoomId()
        val saved = savedRooms.firstOrNull {
            (!lastId.isNullOrBlank() && it.roomId == lastId) ||
                (lastName != null && it.roomName.equals(lastName, ignoreCase = true))
        } ?: savedRooms.firstOrNull()
        mutableStateOf<PairedDevice?>(saved)
    }

    val startDestination = remember(isTvDevice) {
        when {
            isTvDevice -> "tv"
            !store.hasCompletedCentralConsentPrompt() -> "central_consent"
            rememberedRole == DeviceRole.PARENT_MOBILE && activeParentTarget != null -> "parent"
            else -> "welcome"
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: startDestination
    var parentFullscreen by remember { mutableStateOf(false) }

    val cameraRequiredPerms = remember {
        arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
    }
    val cameraLaunchPerms = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }
    var pendingCameraFromPairing by remember { mutableStateOf(false) }
    var showCameraPermDialog by remember { mutableStateOf(false) }
    var cameraPermPermanentlyDenied by remember { mutableStateOf(false) }

    fun navigateToCameraRole(popToWelcome: Boolean) {
        rememberedRole = store.saveRegisteredRole(DeviceRole.CAMERA)
        DeviceStandbyService.syncRoleUpdate(context)
        if (popToWelcome) {
            navController.navigate("camera") {
                popUpTo("welcome")
            }
        } else {
            navController.navigate("camera")
        }
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasAllPermissions(context, cameraRequiredPerms)) {
            navigateToCameraRole(popToWelcome = pendingCameraFromPairing)
        } else {
            cameraPermPermanentlyDenied = isAnyPermissionPermanentlyDenied(context, cameraRequiredPerms)
            showCameraPermDialog = true
        }
    }

    fun requestCameraAndStart(popToWelcome: Boolean) {
        if (isTvDevice) {
            navController.navigate("tv")
            return
        }
        pendingCameraFromPairing = popToWelcome
        if (hasAllPermissions(context, cameraRequiredPerms)) {
            navigateToCameraRole(popToWelcome)
        } else {
            cameraPermLauncher.launch(cameraLaunchPerms)
        }
    }

    LaunchedEffect(currentRoute, isTvDevice, parentFullscreen) {
        savedRooms = store.getPairedDevices()
        val forceDark = isTvDevice || currentRoute == "camera" || currentRoute == "tv" ||
            (currentRoute == "parent" && parentFullscreen)
        onForceDarkSystemBars(forceDark)
    }

    if (showCameraPermDialog) {
        PermissionRequiredDialog(
            title = "Kamera i mikrofon su potrebni za Bebinu sobu",
            message = "Da bi ovaj telefon radio kao kamera u bebinoj sobi, potrebne su dozvole za kameru i mikrofon. Video i zvuk se ne snimaju.",
            permanentlyDenied = cameraPermPermanentlyDenied,
            onRetryRequest = { cameraPermLauncher.launch(cameraLaunchPerms) },
            onOpenSettings = { openAppSettings(context) },
            onDismiss = { showCameraPermDialog = false }
        )
    }

    NavHost(navController = navController, startDestination = startDestination) {
        composable("central_consent") {
            CentralConsentScreen(
                onFinished = {
                    navController.navigate("welcome") {
                        popUpTo("central_consent") { inclusive = true }
                    }
                }
            )
        }
        composable("welcome") {
            WelcomeScreen(
                hasSavedCamera = activeParentTarget != null,
                savedRooms = savedRooms,
                onSelectBabyRoom = { requestCameraAndStart(popToWelcome = false) },
                onSelectParent = {
                    if (isTvDevice) {
                        navController.navigate("tv")
                    } else if (activeParentTarget != null) {
                        rememberedRole = store.saveRegisteredRole(DeviceRole.PARENT_MOBILE)
                        DeviceStandbyService.syncRoleUpdate(context)
                        navController.navigate("parent")
                    } else {
                        navController.navigate("pairing")
                    }
                },
                onSelectSavedRoom = { room ->
                    if (!isTvDevice) {
                        activeParentTarget = room
                        store.setLastActiveRoom(room.roomId, room.roomName)
                        rememberedRole = store.saveRegisteredRole(DeviceRole.PARENT_MOBILE)
                        DeviceStandbyService.syncRoleUpdate(context)
                        navController.navigate("parent")
                    }
                },
                onOpenPairing = { navController.navigate("pairing") },
                onOpenPreSleepCheck = { navController.navigate("diagnostics") },
                onOpenHistory = { navController.navigate("history") },
                onOpenSettings = { navController.navigate("settings") }
            )
        }
        composable("pairing") {
            PairingScreen(
                onBack = { navController.popBackStack() },
                onStartCameraRoom = { requestCameraAndStart(popToWelcome = true) },
                onConnectParentToRoom = { device ->
                    rememberedRole = store.saveRegisteredRole(DeviceRole.PARENT_MOBILE)
                    DeviceStandbyService.syncRoleUpdate(context)
                    activeParentTarget = device
                    savedRooms = store.getPairedDevices()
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
                    onRoomRenamed = { newName ->
                        activeParentTarget = activeParentTarget?.copy(
                            roomName = newName,
                            deviceName = newName
                        )
                    },
                    onSwitchRoom = { newRoom ->
                        activeParentTarget = newRoom
                        store.setLastActiveRoom(newRoom.roomId, newRoom.roomName)
                    },
                    onOpenPreSleepCheck = { navController.navigate("diagnostics") },
                    onDisconnect = {
                        parentFullscreen = false
                        navController.navigate("welcome") {
                            popUpTo("welcome") { inclusive = true }
                        }
                    },
                    onDeviceRevoked = {
                        parentFullscreen = false
                        savedRooms = store.getPairedDevices()
                        activeParentTarget = savedRooms.firstOrNull()
                        navController.navigate("welcome") {
                            popUpTo("welcome") { inclusive = true }
                        }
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
                onOpenPreSleepCheck = { navController.navigate("diagnostics") },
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
                onOpenSettings = { navController.navigate("settings") }
            )
        }
    }
}
