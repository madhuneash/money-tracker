plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.moneytracker"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "app.moneytracker"
        minSdk = 28 // Android 9: BiometricPrompt and hardware-backed keys
        targetSdk = 37
        versionCode = 37
        versionName = "1.10.0"
        // This project's page on GitHub, for the privacy policy and reports: wherever this copy of it was cloned from.
        val origin = rootDir.resolve("../.git/config").takeIf { it.isFile }?.readText()?.let { Regex("github\\.com[:/]([\\w.-]+/[\\w.-]+?)(?:\\.git)?\\s").find(it)?.groupValues?.get(1) }
        buildConfigField("String", "PROJECT", "\"${origin?.let { "https://github.com/$it" }.orEmpty()}\"")
        // Where "Report this answer" writes to. Set supportEmail=... in your own gradle.properties (in .gradle in your home
        // folder), never here. Without it, a report opens this project's page for problems on GitHub.
        buildConfigField("String", "SUPPORT_EMAIL", "\"${(findProperty("supportEmail") as String?).orEmpty().trim().takeIf { Regex("[\\w.+-]+@[\\w.-]+").matches(it) }.orEmpty()}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The release key lives outside the project, readable only by this Windows account.
    // Without one (a fresh copy of the project), release builds use the debug key: fine for your own phone.
    // To make your own key, see docs/PHONE-APP.md.
    val signing = File(System.getProperty("user.home"), ".money-tracker-signing")
    val haveKey = File(signing, "release.p12").exists()
    signingConfigs {
        create("release") {
            storeFile = File(signing, "release.p12")
            storePassword = File(signing, "password.txt").takeIf { it.exists() }?.readText()?.trim()
            keyAlias = "moneytracker"
            keyPassword = storePassword
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName(if (haveKey) "release" else "debug")
            // Phones use ARM processors; the x86 versions are only for emulators and would double the size.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            // Shrinking also strips names that would make the app easier to pick apart.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // java.time on every supported Android version
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES")
        // Tables for post-quantum ciphers that PDF reading never uses: 4 MB the phone would otherwise scan and store.
        resources.excludes += "org/bouncycastle/pqc/**"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Approved by the user on 2026-12-05.
    implementation("net.zetetic:sqlcipher-android:4.21.0@aar") // whole-database encryption
    implementation("androidx.sqlite:sqlite:2.7.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") // statement PDFs, read in memory only
    implementation("com.google.mlkit:text-recognition:16.0.1") // bill photos: model bundled, runs offline

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation("junit:junit:4.13.2")

    // Tests on a phone or emulator only; none of these go into the app.
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "androidx.compose.animation.ExperimentalAnimationApi",
        )
    }
}
