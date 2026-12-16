/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("herdline.rust")
}

android {
    namespace = "io.github.erikfrish.herdline"
    compileSdk = 37
    ndkVersion = "27.2.12479018"

    defaultConfig {
        // An independent app: it installs beside Bellterm and Bellterm Lab and
        // never takes their updates.
        applicationId = "io.github.erikfrish.herdline"
        // libghostty-vt's Zig code uses ELF thread-local storage, which Android's
        // loader supports from API 29; older releases refuse the library.
        minSdk = 29
        targetSdk = 36
        versionCode = 10288
        versionName = "0.6.234"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    // A release keystore comes from HERDLINE_* environment variables or Gradle
    // properties of the same names, never from the repository; see README.md.
    fun signing(name: String): String? =
        System.getenv(name)?.takeIf { it.isNotEmpty() } ?: providers.gradleProperty(name).orNull
    val keystore = signing("HERDLINE_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = signing("HERDLINE_KEYSTORE_PASSWORD")
                keyAlias = signing("HERDLINE_KEY_ALIAS")
                keyPassword = signing("HERDLINE_KEY_PASSWORD") ?: signing("HERDLINE_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without a release keystore the build still installs, signed with the debug key.
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
        create("qa") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".qa"
            matchingFallbacks += "debug"
        }
    }
    testBuildType = providers.gradleProperty("herdline.testBuildType").orElse("debug").get()

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    sourceSets["main"].jniLibs.directories.add(layout.buildDirectory.dir("rustJniLibs").get().asFile.path)
    sourceSets["main"].assets.directories.add(layout.buildDirectory.dir("legalAssets").get().asFile.path)
    packaging {
        jniLibs.useLegacyPackaging = false
    }
}

// The Rust JNI library (crates/herdline) is built by the herdline.rust plugin (build-logic).
herdlineRust {
    ndkVersion.set(android.ndkVersion)
}
val buildRust = tasks.named("buildRust")
// LICENSE, NOTICE, and the vendored protocol's attribution ship in the APK for
// the licences screen, copied so the repository keeps a single copy of each.
val legalAssets = tasks.register<Copy>("legalAssets") {
    val root = rootProject.layout.projectDirectory
    from(root.file("LICENSE")) { rename { "LICENSE.txt" } }
    from(root.file("NOTICE")) { rename { "NOTICE.txt" } }
    from(root.file("crates/herdr-protocol/NOTICE.md")) { rename { "herdr-protocol-NOTICE.md" } }
    into(layout.buildDirectory.dir("legalAssets/licenses"))
}
tasks.named("preBuild") { dependsOn(buildRust, legalAssets) }

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.stream.webrtc.android)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    debugImplementation(libs.compose.ui.test.manifest)
    "qaImplementation"(libs.compose.ui.test.manifest)
}
