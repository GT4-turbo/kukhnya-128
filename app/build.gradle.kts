plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.kukhnya128"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.kukhnya128"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.0.0-s5"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    implementation(files("libs/libbox.aar"))
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.22")
    implementation(files("libs/zxing-core.jar"))
}
