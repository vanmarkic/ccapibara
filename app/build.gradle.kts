plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.ccapibara.rpsync"
    compileSdk = 37
    compileSdkMinor = 1 // Compose 1.13 exige 37.1

    defaultConfig {
        applicationId = "com.ccapibara.rpsync"
        minSdk = 29
        targetSdk = 37
        versionCode = 13
        versionName = "0.6.0"
    }

    // Clé de signature locale : chemin et secrets via variables d'environnement, jamais commités.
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
    testOptions { unitTests.isIncludeAndroidResources = true }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }
// Schémas Room exportés, lus par MigrationTestHelper. Les tests unitaires (Robolectric) ne voient que les
// assets de la variante : on les ajoute donc à « debug » seulement (quelques Ko, jamais dans la release).
android.sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")

// Pilote d'interface (tests utilisateurs synthétiques) : -Ddriver.out / -Ddriver.steps
tasks.withType<Test>().configureEach {
    System.getProperties().forEach { (k, v) -> if (k.toString().startsWith("driver.")) systemProperty(k.toString(), v.toString()) }
    outputs.upToDateWhen { System.getProperty("driver.out") == null }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.material.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.core.ktx)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Hilt 2.61 embarque kotlin-metadata-jvm 2.4 : forcer la version alignée sur Kotlin 2.5
    ksp(libs.kotlin.metadata.jvm)
    annotationProcessor(libs.kotlin.metadata.jvm)
    implementation(libs.hilt.work)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.androidx.compiler)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime)
    implementation(libs.coil.compose)
    implementation(libs.exifinterface)
    implementation(libs.datastore.preferences)
    implementation(libs.tink.android)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.work.testing)
    testImplementation(libs.room.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
}

// Classpath du pilote d'interface, pour le lancer hors Gradle (plusieurs testeurs en parallèle)
tasks.register("printTestClasspath") {
    val cp = files(tasks.named<Test>("testDebugUnitTest").map { it.classpath })
    inputs.files(cp)
    doLast { println("CP=" + cp.asPath) }
}
