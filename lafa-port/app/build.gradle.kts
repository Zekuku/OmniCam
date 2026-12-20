plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "local.jiege.camera"
    compileSdk = 37
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "local.zk.camera"
        // COUI (io.github.itoseo:coui) declares minSdkVersion 31 in its AAR manifest;
        // the merger refuses a lower app minSdk. The module targets RMX5200 / Android 16.
        minSdk = 31
        targetSdk = 35
        versionCode = 1400
        versionName = "1.4.0"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_STL=c++_static") }
        }
    }

    val releaseKey = rootProject.file(providers.environmentVariable("OMNICAM_KEYSTORE").orElse("port.keystore").get())
    if (releaseKey.isFile) signingConfigs {
        create("port") {
            storeFile = releaseKey
            storePassword = System.getenv("OMNICAM_STORE_PASSWORD")
                ?: error("OMNICAM_STORE_PASSWORD is required with a release keystore")
            keyAlias = System.getenv("OMNICAM_KEY_ALIAS")
                ?: error("OMNICAM_KEY_ALIAS is required with a release keystore")
            keyPassword = System.getenv("OMNICAM_KEY_PASSWORD")
                ?: error("OMNICAM_KEY_PASSWORD is required with a release keystore")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseKey.isFile) signingConfig = signingConfigs.getByName("port")
            vcsInfo.include = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    packaging {
        // LSPosed loads the native part straight from the APK (assets/native_init).
        jniLibs.useLegacyPackaging = false
    }
}

dependencies {
    compileOnly(files("libs/api-82.jar"))
    implementation("org.luckypray:dexkit:2.3.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    // COUI: the component UI kit the reference Opus 3.4.0 app is built with (locked version).
    implementation("io.github.itoseo:coui:0.0.1-alpha11")
    implementation("io.github.itoseo:coui-icons:0.0.1-alpha11")
    implementation("androidx.dynamicanimation:dynamicanimation:1.1.0")
}
