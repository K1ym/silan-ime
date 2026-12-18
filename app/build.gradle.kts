plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("app.cash.paparazzi")
}

android {
    namespace = "io.silan.ime"
    compileSdk = 35
    // Must match the NDK the librime prebuilts were built with (scripts/fetch-deps.sh).
    ndkVersion = "28.0.13004108"

    defaultConfig {
        applicationId = "io.silan.ime"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DPREBUILT_DIR=${rootProject.file("third_party/prebuilt").absolutePath}",
                )
            }
        }
    }

    buildTypes {
        debug {
            // arm64-only by default to halve install time over the tablet link; pass
            // -Pime.debugAbis=arm64-v8a,x86_64 for an emulator build.
            val debugAbis = (findProperty("ime.debugAbis") as String?)?.split(",") ?: listOf("arm64-v8a")
            ndk { abiFilters += debugAbis }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk { abiFilters += listOf("arm64-v8a") }
        }
    }

    packaging {
        jniLibs {
            pickFirsts += "lib/*/libc++_shared.so"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation(files(rootProject.file("third_party/sherpa-onnx/sherpa-onnx-static-link-onnxruntime-2.0.4.aar")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
