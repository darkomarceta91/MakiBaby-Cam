package com.makibaby.sleep

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import com.makibaby.sleep.ui.navigation.MakiBabyNavHost
import com.makibaby.sleep.ui.theme.CreamCanvas
import com.makibaby.sleep.ui.theme.MidnightBlue
import com.makibaby.sleep.ui.theme.MakiBabySleepTheme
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
            MakiBabySleepTheme {
                var allGranted by remember {
                    mutableStateOf(
                        isTvDevice || requiredPermissions.all {
                            ContextCompat.checkSelfPermission(this, it) == PermissionChecker.PERMISSION_GRANTED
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

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = if (isTvDevice) MidnightBlue else CreamCanvas
                ) {
                    if (allGranted) {
                        MakiBabyNavHost(isTvDevice = isTvDevice)
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Dozvole za rad aplikacije",
                                style = MaterialTheme.typography.headlineSmall
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "MakiBaby Sleep zahteva kameru, mikrofon i obaveštenja za siguran nadzor bebe. Video i zvuk se nikada ne snimaju.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            Button(onClick = { launcher.launch(requiredPermissions) }) {
                                Text("Odobri dozvole")
                            }
                        }
                    }
                }
            }
        }
    }
}
