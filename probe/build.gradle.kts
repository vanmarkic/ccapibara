// Application de sonde CCAPI (phase 0) — distincte de l'app RP Sync.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.ccapibara.rpsync.probe"
    compileSdk = 37
    compileSdkMinor = 1 // Compose 1.13 exige 37.1

    defaultConfig {
        applicationId = "com.ccapibara.rpsync.probe"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0-probe"
    }

    // Clé de signature locale : chemins et secrets via variables d'environnement, jamais commités.
    val ksPath = System.getenv("RPSYNC_KEYSTORE")
    signingConfigs {
        if (ksPath != null) create("release") {
            storeFile = file(ksPath)
            storePassword = System.getenv("RPSYNC_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("RPSYNC_KEY_ALIAS")
            keyPassword = System.getenv("RPSYNC_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (ksPath != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.core.ktx)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.coroutines.test)
}
