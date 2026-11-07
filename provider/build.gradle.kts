plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "snapshot.provider.appmanager"
    compileSdk = 36

    defaultConfig {
        minSdk = 28

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    // Instrumented tests exec libtar-cli.so. The test APK must extract native
    // libraries; app-private storage is noexec on this targetSdk.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }
    sourceSets {
        getByName("main") {
            aidl {
                directories += "src/main/aidl"
            }
        }
    }
}

kotlin {
    compilerOptions {
        languageVersion = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_3
    }
}

dependencies {
    implementation(project(":api"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)

    // Root service dependencies
    implementation(libs.libsu.core)
    implementation(libs.libsu.service)
    implementation(libs.libsu.nio)

    // Hidden API
    implementation(project(":hiddenapi"))
    implementation(project(":systemapi"))


    // Native library
    implementation(project(":io-nativefs"))
    implementation(project(":io-tar"))
    implementation(project(":io-zstd"))

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)


}
