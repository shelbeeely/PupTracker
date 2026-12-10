import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

fun loadBundledSecret(name: String, defaultFallback: String = ""): String {
    val envVal = System.getenv(name)?.trim()
    if (!envVal.isNullOrEmpty() && !envVal.endsWith("_DEFAULT_VALUE")) return envVal
    val envFile = rootProject.file(".env")
    if (envFile.isFile) {
        val props = Properties()
        envFile.inputStream().use { props.load(it) }
        val fileVal = props.getProperty(name)?.trim()
        if (!fileVal.isNullOrEmpty() && !fileVal.endsWith("_DEFAULT_VALUE")) return fileVal
    }
    return defaultFallback
}

fun escapeBuildConfig(raw: String): String =
    "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.puptracker.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aistudio.puptracker.kmxpwq"
        minSdk = 24
        targetSdk = 36
        versionCode = 34
        versionName = "2.5.11"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "GITHUB_RELEASE_PAT", escapeBuildConfig(loadBundledSecret("GITHUB_RELEASE_PAT")))
        buildConfigField("String", "GITHUB_RELEASE_REPO", escapeBuildConfig(loadBundledSecret("GITHUB_RELEASE_REPO")))
        buildConfigField("String", "GITHUB_RELEASE_CHANNEL", escapeBuildConfig(loadBundledSecret("GITHUB_RELEASE_CHANNEL", "stable")))
        buildConfigField("String", "GITHUB_SIGNING_PUBKEY", escapeBuildConfig(loadBundledSecret("GITHUB_SIGNING_PUBKEY")))
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
}
