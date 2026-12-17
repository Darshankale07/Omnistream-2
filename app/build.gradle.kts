import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.omnistream.kxrmzv"
    minSdk = 24
    targetSdk = 36
    val resolvedVersionCode = providers.gradleProperty("versionCode").orNull?.trim()?.toIntOrNull()
      ?: System.getenv("OMNISTREAM_VERSION_CODE")?.trim()?.toIntOrNull()
      ?: 1
    val resolvedVersionName = providers.gradleProperty("versionName").orNull?.trim()?.takeIf { it.isNotEmpty() }
      ?: System.getenv("OMNISTREAM_VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() }
      ?: "1.0"
    versionCode = resolvedVersionCode.coerceAtLeast(1)
    versionName = resolvedVersionName

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    // Zero-config remote provider manifest + compiled HTTPS fallback defaults
    buildConfigField(
      "String",
      "PROVIDERS_CONFIG_URL",
      "\"https://raw.githubusercontent.com/Darshankale07/Omnistream-2/main/providers.json\"",
    )
    buildConfigField(
      "String",
      "TMDB_PROXY_DEFAULT_URL",
      "\"\"",
    )
    buildConfigField(
      "String",
      "MEDIA_STREAM_DEFAULT_URL",
      "\"\"",
    )
    buildConfigField(
      "String",
      "ENRICHMENT_PROXY_DEFAULT_URL",
      "\"\"",
    )
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isDebuggable = false
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      ndk {
        abiFilters += listOf("arm64-v8a", "armeabi-v7a")
      }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        it.maxHeapSize = "2048m"
        it.systemProperty(
          "robolectric.dependency.repo.url",
          System.getProperty("robolectric.dependency.repo.url")
            ?: "https://maven-central.storage-download.googleapis.com/maven2",
        )
      }
    }
  }
  packaging {
    jniLibs {
      // Ensure android:extractNativeLibs="true" so prebuilt 4KB-aligned native libraries (e.g., libquickjs.so)
      // extract cleanly across Android 11-15+ including 16 KB page-size devices.
      useLegacyPackaging = true
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  // implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.database)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.common)
  implementation(libs.androidx.media3.datasource.okhttp)
  implementation(libs.androidx.media3.session)
  implementation(libs.nextlib.media3ext)
  implementation(libs.androidx.palette.ktx)
  implementation(libs.androidx.work.runtime.ktx)
  // implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.okhttp.dnsoverhttps)
  implementation(libs.quickjs.kt)
  implementation(libs.jsoup)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  debugImplementation(libs.androidx.compose.ui.tooling.preview)
  debugImplementation(libs.logging.interceptor)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}

configurations.configureEach {
  if (name.contains("UnitTestRuntimeClasspath")) {
    resolutionStrategy.dependencySubstitution {
      substitute(module("io.github.dokar3:quickjs-kt"))
        .using(module("io.github.dokar3:quickjs-kt-jvm:1.0.0-alpha13"))
        .because("Use host JVM native QuickJS binaries during local unit tests")
      substitute(module("io.github.dokar3:quickjs-kt-android"))
        .using(module("io.github.dokar3:quickjs-kt-jvm:1.0.0-alpha13"))
        .because("Use host JVM native QuickJS binaries during local unit tests")
    }
  }
}

// Fail fast if a signed release packaging/assembly task runs without valid signing credentials.
gradle.taskGraph.whenReady {
  val releaseSigningTasks = setOf(
    "assembleRelease",
    "bundleRelease",
    "packageRelease",
    "packageReleaseBundle",
    "signReleaseBundle",
  )
  val needsReleaseSigning = allTasks.any { it.project.path == project.path && it.name in releaseSigningTasks }
  if (needsReleaseSigning) {
    val keystorePath = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
      ?: "${rootDir}/my-upload-key.jks"
    val keystoreFile = file(keystorePath)
    val missing = buildList {
      if (!keystoreFile.isFile) add("KEYSTORE_PATH (file not found at $keystorePath)")
      if (System.getenv("STORE_PASSWORD").isNullOrBlank()) add("STORE_PASSWORD")
      if (System.getenv("KEY_PASSWORD").isNullOrBlank()) add("KEY_PASSWORD")
    }
    if (missing.isNotEmpty()) {
      throw GradleException(
        "Release signing failed fast — missing required signing configuration: ${missing.joinToString(", ")}. " +
          "Set KEYSTORE_PATH (or place my-upload-key.jks at repo root), STORE_PASSWORD, and KEY_PASSWORD (keyAlias = \"upload\").",
      )
    }
  }
}
