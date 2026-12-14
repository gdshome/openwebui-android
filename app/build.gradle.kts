import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version number = number of git commits, so every new build counts as an update.
val commitCount: Int = try {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
        .standardOutput.asText.get().trim().toInt()
} catch (e: Exception) {
    1
}

// Signing key: see the comment in android { signingConfigs } below.
val keystore: File = file("signing/openwebui-chat.p12")
val localProps = Properties()
rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { stream -> localProps.load(stream) }
val keystorePassword: String? = System.getenv("SIGNING_PASSWORD")?.takeIf { it.isNotBlank() }
    ?: localProps.getProperty("signing.password")
val hasAppKey: Boolean = keystore.exists() && keystorePassword != null

android {
    namespace = "com.example.openwebuichat"
    compileSdk = 35

    defaultConfig {
        // A unique ID of our own (com.example.* is a placeholder, and looks untrustworthy to scanners).
        applicationId = "io.github.gdshome.openwebuichat"
        minSdk = 26
        targetSdk = 35
        versionCode = commitCount
        versionName = "1.0.$commitCount"

        // Where the app looks for updates (GitHub Releases). On GitHub Actions this is the
        // repository being built, so a fork updates from itself.
        val updateRepo = System.getenv("GITHUB_REPOSITORY") ?: "gdshome/openwebui-android"
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }

    // One fixed key for every build, so a new APK installs over the old one (Android only
    // accepts updates signed with the same key). The key is not in the repo:
    //  - GitHub Actions: secrets KEYSTORE_BASE64 + KEYSTORE_PASSWORD (see README)
    //  - Android Studio: put the key at app/signing/openwebui-chat.p12 and
    //    signing.password=... in local.properties
    // Without it, builds fall back to a throwaway debug key (updates then need a reinstall).
    if (hasAppKey) {
        signingConfigs {
            create("app") {
                storeFile = keystore
                storePassword = keystorePassword
                keyAlias = "openwebui-chat"
                keyPassword = keystorePassword
            }
        }
    }
    val appSigning = if (hasAppKey) signingConfigs.getByName("app") else signingConfigs.getByName("debug")

    buildTypes {
        debug {
            signingConfig = appSigning
        }
        release {
            signingConfig = appSigning
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Fingerprint / face / screen-lock prompt for the app lock
    implementation("androidx.biometric:biometric:1.1.0")
    // AppCompat theme: the fingerprint dialog on Android 8 is an AppCompat dialog
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Markdown rendering for replies
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("io.noties.markwon:ext-latex:4.6.2")      // maths
    implementation("io.noties.markwon:inline-parser:4.6.2")  // needed for inline maths
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
