import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing comes from the environment (GitHub Actions) or from keystore.properties, which is not in
// version control. Without either, the release build is signed with the debug key so it can still be tested.
val keys = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    for ((k, e) in listOf("storeFile" to "KEYSTORE_FILE", "storePassword" to "KEYSTORE_PASSWORD", "keyAlias" to "KEY_ALIAS", "keyPassword" to "KEY_PASSWORD")) System.getenv(e)?.trim()?.takeIf { it.isNotEmpty() }?.let { setProperty(k, it) }
}

// version.properties holds major.minor. The release workflow counts the last number up and passes it with -PpatchVersion.
val base = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }.getProperty("base").trim()
val patch = (findProperty("patchVersion") as String? ?: "0").toInt()
val (major, minor) = base.split(".").map { it.toInt() }

// Where the app looks for updates. Tests point it at a local server.
val updateUrl = findProperty("updateUrl") as String? ?: "https://github.com/riyadmondol2006/VidKiln/releases"

android {
    namespace = "com.riyadm.vidkiln"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.riyadm.vidkiln"
        minSdk = 26
        targetSdk = 36
        versionCode = major * 1_000_000 + minor * 1000 + patch
        versionName = "$base.$patch"
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
        manifestPlaceholders["cleartext"] = updateUrl.startsWith("http://").toString()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += (findProperty("abis") as String? ?: "arm64-v8a,armeabi-v7a,x86_64").split(",") }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    signingConfigs {
        if (keys.size == 4) create("release") {
            storeFile = rootProject.file(keys.getProperty("storeFile")); storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias"); keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    androidResources { noCompress += "ogg" /* played straight from the app file. The models end in .lite because the build never packs .tflite files */ }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    splits { abi { isEnable = findProperty("splitApks") == "true"; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = true } }
    lint { checkReleaseBuilds = false; disable += setOf("MissingTranslation") }
}

kotlin { compilerOptions { freeCompilerArgs.add("-opt-in=androidx.compose.material3.ExperimentalMaterial3Api,androidx.compose.foundation.ExperimentalFoundationApi,androidx.compose.foundation.layout.ExperimentalLayoutApi") } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.google.ai.edge.litert:litert:2.5.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
