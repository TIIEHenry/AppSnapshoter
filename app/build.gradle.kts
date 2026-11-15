plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.ksp)
    id("kotlin-kapt")
    alias(libs.plugins.refine)
    alias(libs.plugins.navigation.safe.args)
}

fun signingSetting(name: String): String? {
    System.getenv(name)?.takeIf { it.isNotEmpty() }?.let { return it }
    return (findProperty(name) as? String)?.takeIf { it.isNotEmpty() }
}

val snapshotReleaseStoreFile = signingSetting("SNAPSHOT_RELEASE_STORE_FILE")
val snapshotReleaseStorePassword = signingSetting("SNAPSHOT_RELEASE_STORE_PASSWORD")
val snapshotReleaseKeyAlias = signingSetting("SNAPSHOT_RELEASE_KEY_ALIAS")
val snapshotReleaseKeyPassword = signingSetting("SNAPSHOT_RELEASE_KEY_PASSWORD")
val snapshotReleaseSigningReady = listOf(
    snapshotReleaseStoreFile,
    snapshotReleaseStorePassword,
    snapshotReleaseKeyAlias,
    snapshotReleaseKeyPassword,
).all { it != null }

if (!snapshotReleaseSigningReady) {
    val missing = listOf(
        "SNAPSHOT_RELEASE_STORE_FILE" to snapshotReleaseStoreFile,
        "SNAPSHOT_RELEASE_STORE_PASSWORD" to snapshotReleaseStorePassword,
        "SNAPSHOT_RELEASE_KEY_ALIAS" to snapshotReleaseKeyAlias,
        "SNAPSHOT_RELEASE_KEY_PASSWORD" to snapshotReleaseKeyPassword,
    ).filter { it.second == null }.map { it.first }
    if (missing.size < 4) {
        logger.warn(
            "Release signing is incomplete (missing ${missing.joinToString(", ")}); " +
                "the release APK will be unsigned and will not fall back to the debug keystore."
        )
    }
}

android {
    namespace = "tiiehenry.android.app.snapshot"
    compileSdk = 36

    defaultConfig {
        applicationId = "tiiehenry.android.app.snapshot"
        minSdk = 28
        targetSdk = 36
        versionCode = 6
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (snapshotReleaseSigningReady) {
            create("release") {
                storeFile = rootProject.file(snapshotReleaseStoreFile!!)
                storePassword = snapshotReleaseStorePassword!!
                keyAlias = snapshotReleaseKeyAlias!!
                keyPassword = snapshotReleaseKeyPassword!!
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Unsigned unless all four release signing values are set. Do not fall back to debug.
            if (snapshotReleaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        viewBinding = true
        dataBinding = true
        buildConfig = true
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // libtar-cli.so is execve'd. With extractNativeLibs left false the package
    // manager never puts it on disk, and this targetSdk mounts app-private
    // storage noexec, so the only executable copy is the extracted native lib.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    compilerOptions {
        languageVersion = org.jetbrains.kotlin.gradle.dsl.KotlinVersion.fromVersion("2.3")
    }
}

dependencies {
    implementation(project(":api"))
    implementation(project(":instance-sdk"))

    // Provider implementations
    implementation(project(":provider"))

    // AndroidX
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.blurview)

    // Jetpack Components
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.constraintlayout)

    // Navigation
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)

    // MMKV
    implementation(libs.mmkv)

    // FastJSON2
    implementation(libs.fastjson2)

    // Glide
    implementation(libs.glide)
    kapt(libs.glide.compiler)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // DocumentFile
    implementation(libs.androidx.documentfile)

    // Root service libraries
    implementation(libs.libsu.core)
    implementation(libs.libsu.service)

    testImplementation(libs.junit)
    // 单测类路径上的 android.jar 里 org.json 是桩；协议断言要用真实实现。
    testImplementation(libs.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
