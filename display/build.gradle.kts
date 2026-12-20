plugins {
    id("com.android.library")
}

android {
    namespace = "com.openvm.x11"
    // Keep in lockstep with :app — API 37.2 required by the compose/core 1.19 toolchain.
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 26
        ndk {
            // arm64-v8a is the production ABI; extra ABIs come from the same
            // -Popenvm.extraAbis=... property the app module uses (CI E2E builds
            // an x86_64 debug APK so libXlorie etc. load on the emulator).
            val extra = (findProperty("openvm.extraAbis") as String?)
                ?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
            abiFilters += listOf("arm64-v8a") + extra
        }
        buildConfigField("String", "APPLICATION_ID", "\"com.openvm\"")
        buildConfigField("String", "COMMIT", "\"embedded\"")
        buildConfigField("String", "VERSION_NAME", "\"embedded\"")
        externalNativeBuild {
            cmake {
                arguments("-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384")
            }
        }
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    ndkVersion = "28.2.13676358"

    sourceSets {
        getByName("main") {
            manifest.srcFile("src/main/AndroidManifest.xml")
            java.setSrcDirs(listOf("src/main/java"))
            aidl.srcDirs("src/main/aidl")
            res.srcDirs("src/main/res")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.11.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.preference:preference:1.2.1")
    implementation("androidx.viewpager:viewpager:1.1.0")
}
