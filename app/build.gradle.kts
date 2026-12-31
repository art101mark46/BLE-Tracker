plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "uk.co.fullcircle.trackerinspector"
    compileSdk = 35
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    val signingFile = System.getenv("BLE_SIGNING_STORE_FILE")
    if (!signingFile.isNullOrBlank()) {
        signingConfigs.create("production") {
            storeFile = file(signingFile)
            storePassword = requireNotNull(System.getenv("BLE_SIGNING_STORE_PASSWORD"))
            keyAlias = requireNotNull(System.getenv("BLE_SIGNING_KEY_ALIAS"))
            keyPassword = requireNotNull(System.getenv("BLE_SIGNING_KEY_PASSWORD"))
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("production")
    }
    defaultConfig {
        applicationId = "uk.co.fullcircle.trackerinspector"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "1.0.0"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
