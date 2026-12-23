import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * Shared app shell: one place for DI wiring (AppContainer / RiderScope) and the root
 * DaftApp navigation, so :app:android and :app:desktop only add platform services.
 * Only :app:shared and :app:{android,desktop} may depend on more than one :feature:* module.
 */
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
            implementation(libs.lifecycle.runtime.compose)
            implementation(compose.ui)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.datetime)
            implementation(libs.ktor.client.core)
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
            implementation(project(":feature:ride"))
            implementation(project(":feature:devices"))
            implementation(project(":feature:training"))
            implementation(project(":feature:analysis"))
            implementation(project(":feature:social"))
            implementation(project(":feature:settings"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        val desktopTest by getting {
            kotlin.srcDir(rootProject.file("core/sync/src/testNetwork/kotlin"))
            dependencies {
                implementation(libs.ktor.client.okhttp)
                implementation(compose.desktop.currentOs)
                implementation(compose.desktop.uiTestJUnit4)
                implementation(libs.sqlite.bundled)
                implementation(libs.junit)
            }
        }
    }
}

android {
    namespace = "fit.daft.app.shared"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
