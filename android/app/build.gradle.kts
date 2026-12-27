plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zoomplay.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zoomplay.app"
        minSdk = 26
        targetSdk = 34
        versionCode = (findProperty("vc") as String?)?.toIntOrNull() ?: 1
        versionName = "1.${(findProperty("vc") as String?) ?: "0"}"
        // où l'application cherche ses mises à jour (-PupdateUrl : essai sur téléphone virtuel)
        resValue("string", "update_url", (findProperty("updateUrl") as String?)
            ?: "https://api.github.com/repos/ruphinlibote120-spec/Zoomplay/releases/latest")
        manifestPlaceholders["cleartext"] = project.hasProperty("emu").toString()
    }

    // le moteur de téléchargement est lourd : un APK pour tous les téléphones, et un léger pour les récents
    // (-Pemu : version d'essai pour l'émulateur de la compilation)
    splits {
        abi {
            isEnable = true
            reset()
            if (project.hasProperty("emu")) {
                include("x86_64")
                isUniversalApk = false
            } else {
                include("arm64-v8a", "armeabi-v7a")
                isUniversalApk = true
            }
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // l'APK « tous téléphones » ne doit pas embarquer les bibliothèques des PC
            if (!project.hasProperty("emu")) excludes += listOf("lib/x86/**", "lib/x86_64/**")
        }
    }

    signingConfigs {
        create("zoomplay") {
            storeFile = file("../zoomplay.keystore")
            storePassword = "zoomplay"
            keyAlias = "zoomplay"
            keyPassword = "zoomplay"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("zoomplay")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("com.google.guava:guava:33.2.1-android")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
}
