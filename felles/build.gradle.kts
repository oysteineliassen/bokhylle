// Delt av Bokhylle (:app) og Barnebokhylla (:barnebok): bilder, tekstgjenkjenning, import og sortering.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "no.oystein.bokhylle.felles"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    api(project(":core"))

    api(platform("androidx.compose:compose-bom:2024.12.01"))
    api("androidx.compose.material3:material3")
    api("androidx.compose.material:material-icons-extended")
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.ui:ui")
    api("androidx.activity:activity-compose:1.9.3")
    api("androidx.core:core-ktx:1.15.0")
    api("io.coil-kt:coil-compose:2.7.0")
    api("androidx.exifinterface:exifinterface:1.3.7")

    // OCR på telefonen (modellen ligger i appen, virker uten nett) og dokumentskanneren fra Google Play-tjenester.
    api("com.google.mlkit:text-recognition:16.0.1")
    api("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0-beta1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
}
