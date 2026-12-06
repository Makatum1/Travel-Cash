import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.util.Base64
import java.util.Properties
import org.gradle.api.tasks.bundling.Zip

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.travelcash.krmpzv"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    val localProps = Properties().apply {
      val localPropsFile = rootProject.file("local.properties")
      if (localPropsFile.exists()) {
        localPropsFile.inputStream().use { load(it) }
      }
    }
    val geoapifyKey = (localProps.getProperty("GEOAPIFY_API_KEY")
      ?: providers.gradleProperty("GEOAPIFY_API_KEY").orNull
      ?: System.getenv("GEOAPIFY_API_KEY")
      ?: "").trim()
    val mask = byteArrayOf(0x5A, 0x3C, 0x71, 0x1F, 0x4B, 0x6E, 0x2D, 0x53)
    val rawBytes = geoapifyKey.toByteArray(Charsets.UTF_8)
    val xored = ByteArray(rawBytes.size) { i -> (rawBytes[i].toInt() xor mask[i % mask.size].toInt()).toByte() }
    val encodedGeoapifyKey = Base64.getEncoder().encodeToString(xored)
    buildConfigField("String", "GEOAPIFY_KEY_ENC", "\"$encodedGeoapifyKey\"")
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystoreProp =
        providers.gradleProperty("TRAVEL_CASH_STORE_FILE").orNull
          ?: System.getenv("KEYSTORE_PATH")
      val keystorePath = if (keystoreProp != null) {
        val f = file(keystoreProp)
        if (!f.exists() && keystoreProp.contains("Aplicacion/")) {
          keystoreProp.replace("Aplicacion/", "Aplicaciones/")
        } else {
          keystoreProp
        }
      } else {
        "${rootDir}/my-upload-key.jks"
      }
      storeFile = file(keystorePath)
      storePassword =
        providers.gradleProperty("TRAVEL_CASH_STORE_PASSWORD").orNull
          ?: System.getenv("STORE_PASSWORD")
      keyAlias =
        providers.gradleProperty("TRAVEL_CASH_KEY_ALIAS").orNull
          ?: "upload"
      keyPassword =
        providers.gradleProperty("TRAVEL_CASH_KEY_PASSWORD").orNull
          ?: System.getenv("KEY_PASSWORD")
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
      isCrunchPngs = true
      isMinifyEnabled = true
      isShrinkResources = true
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
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

val copyTravelCashReleaseApk =
  tasks.register("copyTravelCashReleaseApk") {
    notCompatibleWithConfigurationCache("Copies release APK to fixed destination path")
    dependsOn("packageRelease")
    doLast {
      val sourceApk = layout.buildDirectory.file("outputs/apk/release/app-release.apk").get().asFile
      val targetApk = layout.buildDirectory.file("outputs/apk/release/TravelCash.apk").get().asFile
      if (sourceApk.exists()) {
        targetApk.parentFile?.mkdirs()
        sourceApk.copyTo(targetApk, overwrite = true)

        val defaultCustomDirStr =
          providers.gradleProperty("TRAVEL_CASH_CUSTOM_APK_DIR").orNull
        if (!defaultCustomDirStr.isNullOrBlank()) {
          try {
            val customDir = file(defaultCustomDirStr)
            customDir.mkdirs()
            val customApk = file("${customDir.absolutePath}/TravelCash.apk")
            sourceApk.copyTo(customApk, overwrite = true)
            logger.lifecycle("TravelCash.apk guardado y sobreescrito con éxito en: ${customApk.absolutePath}")
          } catch (e: Exception) {
            logger.warn("No se pudo copiar el APK al directorio personalizado: ${e.message}")
          }
        }
      }
    }
  }

val bundleTravelCashProjectZip =
  tasks.register<Zip>("bundleTravelCashProjectZip") {
    notCompatibleWithConfigurationCache("Zips project source code for Android Studio")
    archiveFileName.set("TravelCash.zip")
    val defaultCustomDirStr =
      providers.gradleProperty("TRAVEL_CASH_CUSTOM_APK_DIR").orNull
        ?: layout.buildDirectory.dir("outputs/travelcash").get().asFile.absolutePath
    destinationDirectory.set(file(defaultCustomDirStr))

    from(rootDir) {
      exclude("**/build/**")
      exclude("**/.gradle/**")
      exclude("**/.idea/**")
      exclude("**/.git/**")
      exclude("**/.antigravity/**")
      exclude("**/.aistudio/**")
      exclude("**/.kotlin/**")
      exclude("**/.env")
      exclude("**/.env.*")
      exclude("**/local.properties")
      exclude("**/*.jks")
      exclude("**/*.keystore")
      exclude("**/*.p12")
      exclude("**/*.pfx")
      exclude("**/*.apk")
      exclude("**/*.aab")
      exclude("**/*.zip")
    }

    doLast {
      val zipFile = archiveFile.get().asFile
      logger.lifecycle("TravelCash.zip guardado y sobreescrito con éxito en: ${zipFile.absolutePath}")
    }
  }

tasks.matching { it.name == "assembleRelease" }.configureEach {
  finalizedBy(copyTravelCashReleaseApk, bundleTravelCashProjectZip)
}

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
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.play.services.location)
  implementation(libs.play.services.auth)
  implementation(libs.osmdroid.android)
  // implementation(libs.maps.compose)
  // implementation(libs.play.services.maps)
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
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}

ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}
