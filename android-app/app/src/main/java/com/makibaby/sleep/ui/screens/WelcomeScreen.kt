package com.makibaby.sleep.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.makibaby.sleep.data.local.PairedDevice
import com.makibaby.sleep.data.local.SecureDeviceStore
import com.makibaby.sleep.ui.components.HeroSkyBackdrop
import com.makibaby.sleep.ui.components.SleepingMoonIllustration
import com.makibaby.sleep.ui.theme.MakiTheme
import com.makibaby.sleep.ui.theme.PureWhite
import com.makibaby.sleep.ui.theme.SoftPastelBlue

@Composable
fun WelcomeScreen(
    hasSavedCamera: Boolean,
    savedRooms: List<PairedDevice> = emptyList(),
    onSelectBabyRoom: () -> Unit,
    onSelectParent: () -> Unit,
    onSelectSavedRoom: (PairedDevice) -> Unit = {},
    onOpenPairing: () -> Unit,
    onOpenPreSleepCheck: () -> Unit = {},
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val store = remember { SecureDeviceStore(context) }
    val colors = MakiTheme.colors
    var showOnboarding by remember { mutableStateOf(!store.getSettings().onboardingCompleted) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.screenBackgroundBrush)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.fillMaxWidth()
            ) {
                HeroSkyBackdrop(
                    isDark = colors.isDark,
                    modifier = Modifier.matchParentSize()
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    SleepingMoonIllustration(
                        isDark = colors.isDark,
                        modifier = Modifier.size(116.dp)
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "MAKIBABY SLEEP",
                        style = MaterialTheme.typography.displaySmall,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Bezbednost i miran san vašeg mališana.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentSoft.copy(alpha = if (colors.isDark) 0.72f else 0.85f))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Šifrovana privatna veza · Bez snimanja",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textPrimary
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Izaberite ulogu ovog uređaja",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                // Option 1: Bebina soba
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .clickable(onClick = onSelectBabyRoom),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (colors.isDark) 0.dp else 2.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    Brush.linearGradient(
                                        if (colors.isDark) listOf(Color(0xFF1F3868), Color(0xFF132447))
                                        else listOf(Color(0xFF0E1D3B), Color(0xFF234078))
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Videocam,
                                contentDescription = null,
                                tint = SoftPastelBlue,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Bebina soba",
                                style = MaterialTheme.typography.headlineSmall,
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "Kamera koja ostaje pored kreveca i kontroliše ko gleda sobu.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = colors.textSecondary
                        )
                    }
                }

                // Option 2: Roditelj
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .clickable(onClick = onSelectParent),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurfaceSoft),
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = if (colors.isDark) 0.45f else 0.30f)),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (colors.isDark) 0.dp else 2.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    Brush.linearGradient(
                                        if (colors.isDark) listOf(Color(0xFF315A9F), Color(0xFF1E3C72))
                                        else listOf(Color(0xFF285EC7), Color(0xFF4B82E6))
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Smartphone,
                                contentDescription = null,
                                tint = PureWhite,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Roditelj",
                                style = MaterialTheme.typography.headlineSmall,
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = if (hasSavedCamera) {
                                    "Dodirnite da odmah vidite i čujete bebu u pozadini."
                                } else {
                                    "Pratite sliku i zvuk uživo sa svog telefona."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = colors.accent
                        )
                    }
                }

                if (savedRooms.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Sačuvane bebine sobe (${savedRooms.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            savedRooms.forEach { room ->
                                OutlinedButton(
                                    onClick = { onSelectSavedRoom(room) },
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = colors.cardSurface,
                                        contentColor = colors.textPrimary
                                    )
                                ) {
                                    Text(room.roomName, maxLines = 1)
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onOpenPreSleepCheck,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.cardSurfaceSoft,
                        contentColor = colors.textPrimary
                    )
                ) {
                    Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.accent)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Test prije spavanja", fontWeight = FontWeight.SemiBold)
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.cardSurface),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Kako se povezuje (3 laka koraka)",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "1. Na uređaju u sobi izaberite „Bebina soba” — soba dobija jedinstveni naziv.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                        Text(
                            text = "2. Na telefonu roditelja unesite naziv sobe ili skenirajte QR kod bez lozinke.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                        Text(
                            text = "3. Odobrite pristup na kameri i zvuk radi pouzdano i kada zaključate ekran.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenPairing,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.cardSurface,
                            contentColor = colors.textPrimary
                        )
                    ) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Poveži uređaje", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onOpenHistory,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = colors.cardSurface,
                            contentColor = colors.textPrimary
                        )
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Istorija", maxLines = 1)
                    }
                }

                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.cardSurface,
                        contentColor = colors.textPrimary
                    )
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Podešavanja i privatnost")
                }

                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }

    if (showOnboarding) {
        AlertDialog(
            onDismissRequest = {
                store.saveSettings(store.getSettings().copy(onboardingCompleted = true))
                showOnboarding = false
            },
            containerColor = colors.cardSurface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Dobrodošli u MakiBaby Sleep") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "• Dva telefona: jedan ostaje kao „Bebina soba”, drugi koristite kao „Roditelj”.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "• Pozadinski zvuk: tokom nadzora prikazuje se stalno obaveštenje da biste čuli bebu i kada zaključate telefon.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "• Privatnost bez kompromisa: video i zvuk se šifruju direktno i nikada se ne snimaju niti šalju u oblak ili AI servise.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "• Kontrola pristupa: svaki novi uređaj mora biti ručno odobren na telefonu u bebinoj sobi.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        store.saveSettings(store.getSettings().copy(onboardingCompleted = true))
                        showOnboarding = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.buttonPrimaryBg,
                        contentColor = colors.buttonPrimaryFg
                    )
                ) {
                    Text("Razumem i nastavi")
                }
            }
        )
    }
}
