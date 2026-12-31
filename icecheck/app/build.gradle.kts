plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.pro.ice"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pro.ice"
        minSdk = 26
        targetSdk = 36
        versionCode = 24
        versionName = "2.17.1"
        // yt-dlp ships native Python/ffmpeg; phone ABIs only to limit size.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        // Persistent debug key (outside the project, not in the source zip) so
        // every future build installs over the previous one. Past builds each
        // generated a fresh debug key, which broke upgrade installs.
        val persistentKey = file("../../signing/ice-debug.keystore")
        if (persistentKey.exists()) {
            getByName("debug") {
                storeFile = persistentKey
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        // Release key + credentials live outside the repo
        // (~/workspace/signing/, never committed or zipped). If the
        // credentials file is absent the release build stays unsigned
        // rather than falling back to any key in the project.
        val releaseCreds = file("../../signing/ice-release-credentials.txt")
        if (releaseCreds.exists()) {
            val props = releaseCreds.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
                .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
            val releaseKey = file("../../signing/" + (props["storeFile"] ?: "ice-release.keystore"))
            if (releaseKey.exists()) {
                create("release") {
                    storeFile = releaseKey
                    storePassword = props["storePassword"]
                    keyAlias = props["keyAlias"] ?: "ice"
                    keyPassword = props["keyPassword"]
                }
            }
        }
    }
    buildTypes {
        release {
            // Minify stays OFF: R8 shrinking/obfuscation has never been
            // device-tested for ICE; enable only after a tested pass.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            isMinifyEnabled = false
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // yt-dlp's runtime must be extracted to disk to be executed.
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    // Versions from Compose BOM 2024.09.00, spelled out so the build can
    // resolve entirely from a local Maven repository when offline.
    implementation("androidx.compose.ui:ui:1.7.2")
    implementation("androidx.compose.ui:ui-graphics:1.7.2")
    implementation("androidx.compose.ui:ui-tooling-preview:1.7.2")
    implementation("androidx.compose.material3:material3:1.3.0")
    implementation("androidx.compose.foundation:foundation:1.7.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")

    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-common:$media3")

    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.work:work-runtime:2.8.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    val ytdlp = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdlp")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdlp")

    debugImplementation("androidx.compose.ui:ui-tooling:1.7.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20090211")
}
