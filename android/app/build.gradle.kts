plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

// Where the app looks for new versions. Set HUMSET_RELEASES_REPO to use another, or to "" for none.
val releasesRepository = providers.environmentVariable("HUMSET_RELEASES_REPO").orElse("GetMacapy/humset-music").get().trim()
require(releasesRepository.isEmpty() || releasesRepository.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9_.-]+"))) {
    "HUMSET_RELEASES_REPO must be a GitHub repository in owner/repo form."
}

// The kinds of device to build for: all of them in one app, or only those named in -Pabis=arm64-v8a.
// scripts/build-android-core.sh builds the Rust core for the same list.
val allAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
val abis = providers.gradleProperty("abis").orNull?.split(",")?.map { it.trim() } ?: allAbis
require(abis.isNotEmpty() && allAbis.containsAll(abis)) { "-Pabis must be some of ${allAbis.joinToString(",")}." }

android {
    namespace = "local.humset"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "local.humset.app"
        manifestPlaceholders["releasesRepository"] = releasesRepository
        minSdk = 29
        targetSdk = 36
        versionCode = 14
        versionName = "0.7.1"
        // Android refuses to install an app without its kind of native code (INSTALL_FAILED_NO_MATCHING_ABIS).
        // Each kind adds about 20 MB, so releases also have one app for each kind of phone.
        ndk { abiFilters += abis }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal use: signed with the local debug key so it installs without a store.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

chaquopy {
    defaultConfig {
        // The newest Python that Chaquopy has for 32-bit phones: 3.12 and later are 64-bit only.
        version = "3.11"
        // yt-dlp itself is downloaded at run time (checksum-verified), as on the Mac.
        pyc { src = false }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-datasource:1.11.1")
    implementation("androidx.media3:media3-database:1.11.1")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    // Installs baseline-prof.txt so the app's own code starts compiled instead of interpreted.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
