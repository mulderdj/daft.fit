import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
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
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(libs.compose.material3)
            implementation(compose.ui)
            implementation(project(":ui:designsystem"))
            implementation(project(":ui:charts"))
            implementation(libs.kotlinx.serialization.json)
        }
        androidMain.dependencies {
            // MapLibre's default Android renderer (Vulkan) can crash natively when the app comes back from
            // the background with a map open (maplibre-native #5018), so use the OpenGL ES build of the same version.
            implementation(libs.maplibre.compose.get().toString()) {
                exclude(group = "org.maplibre.gl", module = "android-sdk")
            }
            implementation(libs.maplibre.android.opengl)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.maplibre.compose.get().toString()) {
                // maplibre-compose-desktop 0.13.1 publishes an accidental transitive dep on macos-arm64
                exclude(group = "org.jetbrains.compose.desktop", module = "desktop-jvm-macos-arm64")
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        getByName("desktopTest").dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.junit)
        }
        getByName("androidUnitTest").dependencies {
            implementation(libs.junit)
        }
    }
}

android {
    namespace = "fit.daft.ui.maps"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
