plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "fit.daft.app"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "fit.daft.app"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 300
        versionName = "0.3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
    }

    // Per-ABI APKs: MapLibre ships native .so files for every ABI, which made the universal
    // release APK ~72 MB. Play gets the .aab (bundleRelease), which splits by ABI on its own.
    splits {
        abi {
            // AGP cannot shrink resources for ABI splits and a bundle in one build (issuetracker 402800800);
            // bundles split by ABI on Play anyway, so the APK splits are off whenever a bundle task runs.
            isEnable = gradle.startParameter.taskNames.none { it.contains("bundle", ignoreCase = true) }
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        jvmToolchain(21)
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.health.connect)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)

    implementation(project(":app:shared"))
    implementation(project(":feature:ride"))
    implementation(project(":feature:devices"))
    implementation(project(":feature:training"))
    implementation(project(":feature:analysis"))
    implementation(project(":feature:social"))
    implementation(project(":feature:settings"))

    implementation(project(":core:domain"))
    implementation(project(":core:fit"))
    implementation(project(":core:protocol"))
    implementation(project(":core:training"))
    implementation(project(":core:storage"))
    implementation(project(":core:hardware"))
    implementation(project(":core:sync"))
    implementation(project(":core:connectors"))
    implementation(project(":core:ai"))
    implementation(project(":ui:designsystem"))
    implementation(project(":ui:charts"))
    implementation(project(":ui:maps"))

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.sqlite.framework)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.work.testing)
    // Host JVM JNI library for running Android unit tests on the dev/CI host
    testImplementation(libs.secp256k1.kmp.jni.jvm)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
