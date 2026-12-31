import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.openvm.a11y-fix")
}

android {
    namespace = "com.openvm"
    // API 37 (Android 17): required by compose-bom 2026.12.00 / material3 1.5.0 /
    // androidx.core 1.19.0 (AAR metadata minCompileSdk=37). Google publishes only
    // minor platforms for API 37 (android-37.0/37.1/37.2 — no bare android-37);
    // Int 37 resolves to android-37.0, but compose ui/foundation/animation 1.13.1
    // demand 37.1+ (checkDebugAarMetadata), so pin the latest stable minor 37.2.
    compileSdk = 37
    compileSdkMinor = 2

    // Read the signing details from local.properties
    val localProperties = Properties()
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localProperties.load(localPropertiesFile.inputStream())
    }

    defaultConfig {
        applicationId = "com.openvm"
        minSdk = 26
        targetSdk = 36
        
        val gitCommitCount = providers.exec {
            commandLine("git", "rev-list", "--count", "HEAD")
        }.standardOutput.asText.map { it.trim().toInt() }.getOrElse(1)
        
        val overrideVersionCode = localProperties.getProperty("VERSION_CODE")?.toIntOrNull()
        versionCode = overrideVersionCode ?: gitCommitCount
        // CI release builds export OPENVM_VERSION_NAME (the v* tag name, or the
        // rolling "<latest tag>.<commits ahead>" computed by android-release.yml)
        // so the APK's embedded version matches the release assets. Local builds
        // derive the same rolling scheme here: the newest v* tag plus the number
        // of commits ahead of it (v1.5.0 + 63 commits -> 1.5.0.63). The version
        // must never sort BELOW the newest official tag — a plain "1.0.<count>"
        // regressed below tagged releases (1.0.354 < 1.5.0) and made the official
        // v1.5.0 uninstallable over a rolling build (INSTALL_FAILED_VERSION_
        // DOWNGRADE, "invalid APK"). versionCode always stays commit-count-based.
        val envVersionName = System.getenv("OPENVM_VERSION_NAME")?.takeIf { it.isNotBlank() }
        versionName = envVersionName ?: run {
            // Newest v* tag by version sort (v1.5.0), no shell pipes so this works
            // wherever git itself works (same contract as gitCommitCount above).
            val latestTag = providers.exec {
                commandLine("git", "tag", "-l", "v*", "--sort=-v:refname")
            }.standardOutput.asText
                .map { out -> out.trim().lines().firstOrNull { it.isNotBlank() } ?: "" }
                .getOrElse("")
            if (latestTag.isNotEmpty()) {
                val tagCount = providers.exec {
                    commandLine("git", "rev-list", "--count", latestTag)
                }.standardOutput.asText.map { it.trim().toInt() }.getOrElse(0)
                val ahead = gitCommitCount - tagCount
                val base = latestTag.removePrefix("v")
                if (ahead > 0) "$base.$ahead" else base
            } else {
                "1.0.$versionCode"
            }
        }
        
        ndk {
            // arm64-v8a is the production ABI (all prebuilt runtime engines are arm64).
            // Extra ABIs can be injected per-invocation, e.g. so the E2E workflow can
            // build an emulator-installable debug APK: ./gradlew -Popenvm.extraAbis=x86_64 ...
            val extra = (findProperty("openvm.extraAbis") as String?)
                ?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
            abiFilters += listOf("arm64-v8a") + extra
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
        externalNativeBuild {
            cmake {
                cppFlags("")
                arguments("-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384")
            }
        }
    }

    // ABI splits (APK-level, AGP splits DSL — sibling of defaultConfig).
    // OpenVM's prebuilt native engines (jniLibs) exist ONLY for arm64-v8a; the CMake-built parts
    // (display module + terminal.cpp) also target arm64. Splitting per ABI therefore yields
    // exactly two APKs: the arm64-v8a APK (recommended download) and the "universal" APK — the
    // universal APK carries the SAME arm64-only lib set (abiFilters above still applies), it
    // is kept for flexibility (renaming, re-packaging, stores that want one artifact).
    // Deliberately NOT included: armeabi-v7a / x86 / x86_64 would produce broken APKs that
    // install fine and then crash — fewer APKs is better than broken APKs.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }

    signingConfigs {
        create("release") {
            // Deterministic APK signing schemes: v2 + v3 only. v1 (legacy JAR
            // signing) is unnecessary for minSdk 26 and adds review noise.
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
            // Release signing resolution order:
            //   1. CI env-based signing (provided by GitHub Actions secrets — see
            //      .github/workflows/android-release.yml): OPENVM_KEYSTORE_FILE points at the
            //      decoded PKCS12 keystore, plus OPENVM_KEYSTORE_PASSWORD / OPENVM_KEY_ALIAS /
            //      OPENVM_KEY_PASSWORD. A missing/unset file falls through.
            //   2. Manual override in local.properties (all four keys required — ignored
            //      otherwise): RELEASE_STORE_FILE / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS /
            //      RELEASE_KEY_PASSWORD.
            //   3. Debug-key fallback: keeps local dev and fork builds working (open-source
            //      fallback) — every release build stays installable, just debug-signed.
            val envKeystoreFile = System.getenv("OPENVM_KEYSTORE_FILE")
            val lpStoreFile = localProperties.getProperty("RELEASE_STORE_FILE")
            val lpStorePassword = localProperties.getProperty("RELEASE_STORE_PASSWORD")
            val lpKeyAlias = localProperties.getProperty("RELEASE_KEY_ALIAS")
            val lpKeyPassword = localProperties.getProperty("RELEASE_KEY_PASSWORD")
            when {
                envKeystoreFile != null && File(envKeystoreFile).exists() -> {
                    storeFile = File(envKeystoreFile)
                    storePassword = System.getenv("OPENVM_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("OPENVM_KEY_ALIAS")
                    keyPassword = System.getenv("OPENVM_KEY_PASSWORD")
                }
                !lpStoreFile.isNullOrBlank() && !lpStorePassword.isNullOrBlank() &&
                    !lpKeyAlias.isNullOrBlank() && !lpKeyPassword.isNullOrBlank() -> {
                    storeFile = File(lpStoreFile)
                    storePassword = lpStorePassword
                    keyAlias = lpKeyAlias
                    keyPassword = lpKeyPassword
                }
                else -> {
                    // Standard fallback to debug signing for open-source builds
                    val debugConfig = signingConfigs.getByName("debug")
                    storeFile = debugConfig.storeFile
                    storePassword = debugConfig.storePassword
                    keyAlias = debugConfig.keyAlias
                    keyPassword = debugConfig.keyPassword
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
    
    ndkVersion = "28.2.13676358"

    // ✅ Include prebuilt native libraries from jniLibs folder
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    buildTypes {
        debug {
            // Side-by-side with the release install (com.openvm.debug)
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isCrunchPngs = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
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

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += setOf(
                // tawcroot is a static non-PIE ET_EXEC shipped as libtawcroot.so
                "**/libtawcroot.so"
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
        disable += "NullSafeMutableLiveData"
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.localbroadcastmanager:localbroadcastmanager:1.1.0")
    implementation(project(":display"))

    // NIST post-quantum cryptography (FIPS 203 ML-KEM-768, FIPS 204 ML-DSA-65,
    // FIPS 205 SLH-DSA-128s) via the Bouncy Castle lightweight API — no JCE
    // provider registration, so it coexists with the platform's stripped BC.
    // Pinned: PQ classes are verified against this exact version (PQCryptoTest).
    // Must stay >= the version Robolectric pulls transitively (its bc-jdk18on-bom
    // manages 1.86): an older pin loses the version-conflict and the test runtime
    // resolves a bcprov without the NIST PQ classes.
    implementation("org.bouncycastle:bcprov-jdk18on:1.86")

    // Jetpack Compose
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // Real JSON for JVM unit tests (Android SDK org.json is stubbed without Robolectric).
    testImplementation("org.json:json:20261213")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")

    // Instrumented (device/emulator) smoke + Compose UI
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
