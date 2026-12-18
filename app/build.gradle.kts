plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// На CI имя версии однозначно привязано к коммиту, чтобы APK было легко отличить.
val commitVersion = providers.environmentVariable("GITHUB_SHA").orElse("local").get().take(7)
val buildNumber = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull() ?: 1
val persistentSigningEnabled = providers.environmentVariable("ANDROID_SIGNING_KEY_FILE").orNull != null

android {
    namespace = "ru.servionica.terminalmanager"
    compileSdk = 37
    defaultConfig {
        applicationId = "ru.servionica.terminalmanager"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.0 ($commitVersion)"
    }
    if (persistentSigningEnabled) {
        signingConfigs {
            create("persistent") {
                storeFile = file(providers.environmentVariable("ANDROID_SIGNING_KEY_FILE").get())
                storePassword = providers.environmentVariable("ANDROID_SIGNING_KEY_PASSWORD").get()
                keyAlias = "terminal-manager"
                keyPassword = providers.environmentVariable("ANDROID_SIGNING_KEY_PASSWORD").get()
                storeType = "PKCS12"
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (persistentSigningEnabled) signingConfig = signingConfigs.getByName("persistent")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
