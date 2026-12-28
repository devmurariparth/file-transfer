import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.filetransfer.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.filetransfer.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 13
        versionName = "1.2.0"

        val envSignalingUrl = (System.getenv("SIGNALING_URL") ?: "").trim().trimEnd('/')
        val resolvedSignalingUrl = if (
            envSignalingUrl.isNotEmpty() &&
            !envSignalingUrl.contains("localhost", ignoreCase = true) &&
            !envSignalingUrl.contains("127.0.0.1")
        ) {
            envSignalingUrl
        } else {
            "https://file-transfer-webrtc.devmurariparth410.workers.dev"
        }
        buildConfigField("String", "DEFAULT_SIGNALING_URL", "\"$resolvedSignalingUrl\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val storeRel = keystoreProps.getProperty("storeFile")
            if (!storeRel.isNullOrBlank()) {
                storeFile = file(storeRel)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Keep release symbols/bytecode unstripped so WebRTC JNI, Coroutines ServiceLoader,
            // Keystore reflection, and Compose ViewModels run with zero R8 crash risk across OEM ROMs.
            isMinifyEnabled = false
            isShrinkResources = false
            val relCfg = signingConfigs.getByName("release")
            if (relCfg.storeFile?.exists() == true) {
                signingConfig = relCfg
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.activity:activity-compose:1.13.0")

    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("io.github.webrtc-sdk:android-prefixed-stripped:150.7871.09")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    androidTestImplementation(platform("androidx.compose:compose-bom:2025.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
