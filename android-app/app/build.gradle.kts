import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

fun readLocalOrEnvProp(name: String, defaultValue: String = ""): String {
    val envVal = System.getenv(name)
    if (!envVal.isNullOrBlank()) return envVal.trim()
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
        val props = Properties()
        localFile.inputStream().use { props.load(it) }
        val v = props.getProperty(name)
        if (!v.isNullOrBlank()) return v.trim()
    }
    return (project.findProperty(name) as? String)?.trim() ?: defaultValue
}

fun firstNonBlank(vararg names: String, fallback: String = ""): String {
    for (n in names) {
        val v = readLocalOrEnvProp(n, "")
        if (v.isNotBlank()) return v
    }
    return fallback
}

val defaultProductionBackendUrl = "https://makibaby-sleep-signaling.onrender.com"
val prodBackendUrl = firstNonBlank("PUBLIC_BACKEND_URL", "DEFAULT_BACKEND_URL", "RENDER_EXTERNAL_URL", fallback = defaultProductionBackendUrl)
val devBackendUrl = firstNonBlank("DEV_BACKEND_URL", "PUBLIC_BACKEND_URL", "DEFAULT_BACKEND_URL", fallback = defaultProductionBackendUrl)
val castAppId = readLocalOrEnvProp("CAST_APP_ID", "")
val appVersionCode = (System.getenv("ANDROID_VERSION_CODE")?.toIntOrNull() ?: 2)
val appVersionName = (System.getenv("ANDROID_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "2.0.0")

android {
    namespace = "com.makibaby.sleep"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.makibaby.sleep"
        minSdk = 29 // Android 10+
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val escapedCast = castAppId.replace("\"", "\\\"")
        buildConfigField("String", "CAST_APP_ID", "\"$escapedCast\"")
    }

    flavorDimensions += "formFactor"
    productFlavors {
        create("mobile") {
            dimension = "formFactor"
            buildConfigField("boolean", "IS_TV_FLAVOR", "false")
        }
        create("tv") {
            dimension = "formFactor"
            applicationIdSuffix = ".tv"
            versionNameSuffix = "-tv"
            buildConfigField("boolean", "IS_TV_FLAVOR", "true")
        }
    }

    val keystorePath = readLocalOrEnvProp("ANDROID_KEYSTORE_PATH", "")
    val keystorePassword = readLocalOrEnvProp("ANDROID_KEYSTORE_PASSWORD", "")
    val keyAliasProp = readLocalOrEnvProp("ANDROID_KEY_ALIAS", "")
    val keyPasswordProp = readLocalOrEnvProp("ANDROID_KEY_PASSWORD", "")
    val hasSigning = keystorePath.isNotBlank() && file(keystorePath).exists() &&
        keystorePassword.isNotBlank() && keyAliasProp.isNotBlank() && keyPasswordProp.isNotBlank()

    signingConfigs {
        if (hasSigning) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                keyAlias = keyAliasProp
                keyPassword = keyPasswordProp
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val escapedProd = prodBackendUrl.replace("\"", "\\\"")
            buildConfigField("String", "DEFAULT_BACKEND_URL", "\"$escapedProd\"")
            if (hasSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            val escapedDev = devBackendUrl.replace("\"", "\\\"")
            buildConfigField("String", "DEFAULT_BACKEND_URL", "\"$escapedDev\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    // CameraX (mobile camera mode)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // WebRTC (DTLS-SRTP encrypted peer-to-peer + TURN relay)
    implementation(libs.stream.webrtc.android)

    // HTTP REST + WebSocket signaling
    implementation(libs.okhttp)

    // Local Room database for Sleep History
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Encrypted storage for pairing keys
    implementation(libs.androidx.security.crypto)

    // QR Code generation & scanning
    implementation(libs.zxing.core)
    implementation(libs.zxing.android.embedded)

    implementation(libs.kotlinx.coroutines.android)

    // Google Cast Sender (Mobile flavor only)
    "mobileImplementation"(libs.play.services.cast.framework)
    "mobileImplementation"(libs.androidx.mediarouter)
}
