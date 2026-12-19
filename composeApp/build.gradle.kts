import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.compose")
    id("com.android.application")
}

kotlin {
    androidTarget { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    jvm("desktop")                       // used for fast local unit tests of the shared code
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        moduleName = "pdfEditor"
        browser { commonWebpackConfig { outputFileName = "pdfEditor.js" } }
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
            implementation("com.tom-roush:pdfbox-android:2.0.27.0")
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

android {
    namespace = "app.pdfeditor"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.pdfeditor"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
    }
    signingConfigs {
        create("release") {
            // CI generates a keystore (see .github/workflows). Locally the debug key is used instead.
            val ks = System.getenv("PDFEDITOR_KEYSTORE")
            if (ks != null) {
                storeFile = file(ks); storePassword = System.getenv("PDFEDITOR_KS_PASS")
                keyAlias = "pdfeditor"; keyPassword = System.getenv("PDFEDITOR_KS_PASS")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (System.getenv("PDFEDITOR_KEYSTORE") != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources { excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/versions/**") } }
    lint { abortOnError = false; checkReleaseBuilds = false }
}
