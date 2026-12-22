plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val runNumber = (System.getenv("BYGGNR") ?: "1").toInt()

android {
    namespace = "no.oystein.barnebok"
    compileSdk = 35

    defaultConfig {
        applicationId = "no.oystein.barnebok"
        minSdk = 26
        targetSdk = 35
        versionCode = runNumber
        versionName = "1.0.$runNumber"
    }

    // Samme faste nøkkel som Bokhylle, så nye versjoner kan installeres over den gamle.
    signingConfigs {
        create("app") {
            storeFile = file("../app/bokhylle.keystore")
            storeType = "pkcs12"
            storePassword = "bokhylle"
            keyAlias = "bokhylle"
            keyPassword = "bokhylle"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("app")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
        debug { signingConfig = signingConfigs.getByName("app") }
        // Som release, men med testmottakeren, til røyktesten på emulator (x86_64).
        create("qa") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            ndk { abiFilters.clear() }
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += listOf("META-INF/*.kotlin_module", "META-INF/*.version", "META-INF/LICENSE*", "META-INF/NOTICE*") }
    }

    sourceSets {
        for (name in listOf("debug", "qa")) {
            maybeCreate(name).apply {
                java.srcDir("src/testkit/java")
                manifest.srcFile("src/testkit/AndroidManifest.xml")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

ksp { arg("room.generateKotlin", "true") }

dependencies {
    implementation(project(":felles"))
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")
}
