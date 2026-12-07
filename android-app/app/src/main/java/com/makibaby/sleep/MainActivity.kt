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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.makibaby.sleep.ui.components.SleepingMoonIllustration
import com.makibaby.sleep.ui.navigation.MakiBabyNavHost
import com.makibaby.sleep.ui.theme.MakiBabySleepTheme
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.util.DeviceRoleDetector

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val isTvDevice = DeviceRoleDetector.isTvDevice(this)

        val requiredPermissions = if (isTvDevice) {
            emptyArray()
        } else {
            buildList {
                add(Manifest.permission.CAMERA)
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }.toTypedArray()
        }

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
                var allGranted by remember {
                    mutableStateOf(
                        isTvDevice || requiredPermissions.all {
                            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
                        }
                    )
                }

                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    allGranted = results.values.all { it }
                }

                LaunchedEffect(Unit) {
                    if (!allGranted && requiredPermissions.isNotEmpty()) {
                        launcher.launch(requiredPermissions)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(makiColors.screenBackgroundBrush)
                ) {
                    if (allGranted) {
                        MakiBabyNavHost(
                            isTvDevice = isTvDevice,
                            onForceDarkSystemBars = { routeForcesDarkBars = it }
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Card(
                                shape = RoundedCornerShape(28.dp),
                                colors = CardDefaults.cardColors(containerColor = makiColors.cardSurface),
                                border = androidx.compose.foundation.BorderStroke(1.dp, makiColors.cardBorder)
                            ) {
                                Column(
                                    modifier = Modifier.padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    SleepingMoonIllustration(modifier = Modifier.size(90.dp))
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Text(
                                        text = "Dozvole za rad aplikacije",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = makiColors.textPrimary,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = "MakiBaby Sleep zahteva kameru, mikrofon i obaveštenja za siguran nadzor bebe. Video i zvuk se nikada ne snimaju.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = makiColors.textSecondary,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(20.dp))
                                    Button(
                                        onClick = { launcher.launch(requiredPermissions) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp),
                                        shape = RoundedCornerShape(16.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = makiColors.buttonPrimaryBg,
                                            contentColor = makiColors.buttonPrimaryFg
                                        )
                                    ) {
                                        Text("Odobri dozvole")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
