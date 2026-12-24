import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        androidMain.dependencies {
            implementation(libs.secp256k1.kmp)
            implementation(libs.secp256k1.kmp.jni.android)
            implementation(libs.bouncycastle.bcprov)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.secp256k1.kmp)
            implementation(libs.secp256k1.kmp.jni.jvm.linux)
            implementation(libs.secp256k1.kmp.jni.jvm.mingw)
            implementation(libs.bouncycastle.bcprov)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        getByName("androidUnitTest").dependencies {
            // Host JVM JNI library for running Android unit tests on Linux/macOS/Windows CI
            implementation(libs.secp256k1.kmp.jni.jvm)
        }
    }
}

android {
    namespace = "fit.daft.core.protocol"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
