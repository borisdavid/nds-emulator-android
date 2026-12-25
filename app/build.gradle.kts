plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.borisdavid.ndsemu"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "io.github.borisdavid.ndsemu"
        minSdk = 26
        targetSdk = 35
        versionCode = 26
        versionName = "0.14.0"

        ndk {
            // arm64: almost every phone sold since 2017. x86_64: emulators/Chromebooks.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
                cppFlags += listOf("-fexceptions", "-frtti")
            }
        }
    }

    signingConfigs {
        // A fixed key committed to the repo (debug keys are not secret), so
        // every APK built by CI can be installed over the previous one
        // without uninstalling, which would delete the game saves.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            // Even debug builds need an optimised emulator core to be playable.
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DCMAKE_BUILD_TYPE=Release")
                }
            }
        }
        // The APK people install (built by CI): not debuggable, so the app's
        // Kotlin code runs fully optimised and JNI calls skip CheckJNI's
        // checks. Same key as debug builds, so it installs over them.
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DCMAKE_BUILD_TYPE=Release")
                }
            }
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

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        // Lint is not part of the CI checks; don't let it block the APK.
        checkReleaseBuilds = false
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {
    // WebSocket client for online play.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // android.jar only has empty stubs of org.json for JVM tests.
    testImplementation("org.json:json:20240303")
}
