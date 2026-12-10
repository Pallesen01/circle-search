import java.util.Properties

plugins {
    id("com.android.application")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.dpallesen.circle"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.dpallesen.circle"
        minSdk = 33
        targetSdk = 36
        versionCode = 9
        versionName = "0.7.2"
        // GeckoView has no 32-bit x86 build, so leave ONNX Runtime's x86 libraries out too.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // One APK per ABI plus a universal one with all three (much bigger: GeckoView per ABI).
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        create("release") {
            if (keystoreProps.isNotEmpty()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Compress native code: GeckoView's engine is ~150 MB uncompressed.
    packaging { jniLibs { useLegacyPackaging = true } }

    // OCR models are read straight from the APK.
    androidResources { noCompress += "onnx" }
}

// Keep Google's libraries out. GeckoView only uses Play Services FIDO for passkeys.
configurations.configureEach {
    exclude(group = "com.google.android.gms")
    exclude(group = "com.google.firebase")
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview:161.0.20261118180411") // all ABIs
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.google.zxing:core:3.5.3") // QR/barcode decoding, pure Java, Apache-2.0
    testImplementation("junit:junit:4.13.2")
}
