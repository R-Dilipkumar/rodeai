import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
}

val keystoreFile = rootProject.file("keystore.properties")
val keystore = Properties().apply {
  if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) }
}

android {
  namespace = "io.github.rdilipkumar.companion"
  compileSdk { version = release(36) }
  // Installed via Android Studio on this PC. llama.cpp's own example uses NDK 29 / CMake 3.31.6;
  // these are the next releases. (The NDK 28.2 here is broken: its build/ folder is missing.)
  ndkVersion = "30.0.16248370"

  defaultConfig {
    applicationId = "io.github.rdilipkumar.companion"
    minSdk = 31
    targetSdk = 36
    versionCode = 4
    versionName = "0.2.2"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    ndk { abiFilters += (findProperty("companion.abis") as String? ?: "arm64-v8a").split(",") }
    externalNativeBuild {
      cmake {
        arguments += listOf(
          "-DCMAKE_BUILD_TYPE=Release",
          "-DBUILD_SHARED_LIBS=ON",
          "-DLLAMA_BUILD_COMMON=ON",
          "-DLLAMA_OPENSSL=OFF",
          "-DGGML_NATIVE=OFF",
          "-DGGML_BACKEND_DL=ON",
          "-DGGML_CPU_ALL_VARIANTS=ON",
          "-DGGML_LLAMAFILE=OFF",
          // Local copy, so builds work offline (llama.cpp would otherwise download it).
          "-DFETCHCONTENT_SOURCE_DIR_KLEIDIAI=${rootProject.file("third_party/kleidiai/kleidiai-v1.32.0").invariantSeparatorsPath}",
        )
      }
    }
  }

  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/CMakeLists.txt")
      version = "4.1.2"
    }
  }

  signingConfigs {
    if (keystoreFile.exists()) {
      create("release") {
        storeFile = rootProject.file(keystore.getProperty("storeFile"))
        storePassword = keystore.getProperty("storePassword")
        keyAlias = keystore.getProperty("keyAlias")
        keyPassword = keystore.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    debug {
      // -Pcompanion.suffix=.dev installs a test build next to the real app instead of over it.
      applicationIdSuffix = providers.gradleProperty("companion.suffix").orNull
    }
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Real key from keystore.properties when present; without it, the debug key, so fresh clones still build. Never publish that one.
      signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
    }
  }

  packaging {
    // llama.cpp picks its CPU-variant .so at runtime from nativeLibraryDir, so the libs must
    // be extracted to disk at install.
    jniLibs { useLegacyPackaging = true }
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
  // sherpa-onnx 2.0.1 (official AAR from GitHub releases): speech-to-text, TTS, VAD, wake word.
  implementation(files("libs/sherpa-onnx-2.0.1.aar"))

  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.ui.tooling.preview)
  debugImplementation(libs.androidx.compose.ui.tooling)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.service)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  ksp(libs.androidx.room.compiler)
  implementation(libs.androidx.sqlite.bundled)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.shizuku.api)
  implementation(libs.shizuku.provider)
  // To unpack the speech models, which are only published as .tar.bz2.
  implementation(libs.commons.compress)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.junit)
  androidTestImplementation(libs.junit)
}
