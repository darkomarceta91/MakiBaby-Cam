package com.makibaby.sleep

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.makibaby.sleep.service.DeviceStandbyService
import com.makibaby.sleep.ui.navigation.MakiBabyNavHost
import com.makibaby.sleep.ui.theme.MakiBabySleepTheme
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.util.DeviceRoleDetector

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val isTvDevice = DeviceRoleDetector.isTvDevice(this)

        setContent {
            val systemDark = isSystemInDarkTheme()
            var routeForcesDarkBars by remember { mutableStateOf(isTvDevice) }
            val useLightSystemIcons = systemDark || routeForcesDarkBars

            LaunchedEffect(useLightSystemIcons) {
                if (useLightSystemIcons) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(
                            AndroidColor.TRANSPARENT,
                            AndroidColor.TRANSPARENT
                        ),
                        navigationBarStyle = SystemBarStyle.light(
                            AndroidColor.TRANSPARENT,
                            AndroidColor.TRANSPARENT
                        )
                    )
                }
            }

            MakiBabySleepTheme(darkTheme = systemDark) {
                val makiColors = MakiTheme.colors
                val notificationPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { _ -> }

                LaunchedEffect(Unit) {
                    if (!isTvDevice) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val granted = ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!granted) {
                                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                        DeviceStandbyService.ensureRunningIfEligible(this@MainActivity)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(makiColors.screenBackgroundBrush)
                ) {
                    MakiBabyNavHost(
                        isTvDevice = isTvDevice,
                        onForceDarkSystemBars = { routeForcesDarkBars = it }
                    )
                }
            }
        }
    }
}
