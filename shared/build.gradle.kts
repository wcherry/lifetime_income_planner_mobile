import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.androidLibrary)
}

kotlin {
    jvmToolchain(17)

    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    // Runs the engine's golden-fixture tests on the Mac without a device.
    jvm()
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("jdk") {
                withJvm()
                withAndroidTarget()
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            implementation(libs.cryptography.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        // Android and the JVM share the JDK crypto provider and java.util.zip.
        getByName("jdkMain").dependencies { implementation(libs.cryptography.provider.jdk) }
        iosMain.dependencies {
            implementation(libs.cryptography.provider.apple)
            implementation(libs.cryptography.provider.cryptokit)
        }
    }
}

android {
    namespace = "dev.williamcherry.lifetimeincome.shared"
    compileSdk = libs.versions.androidCompileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.androidMinSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Golden fixtures copied from the Mac app's tests (scripts/sync_from_mac.py).
tasks.withType<Test>().configureEach {
    systemProperty("fixtures.dir", rootProject.projectDir.resolve("shared/src/jvmTest/resources/fixtures").canonicalPath)
    systemProperty("planfiles.dir", rootProject.projectDir.resolve("shared/src/jvmTest/resources/planfiles").canonicalPath)
}
