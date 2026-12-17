import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.services)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun configValue(propKey: String, envKey: String, default: String = ""): String {
    val raw = (project.findProperty(propKey) as? String)
        ?: System.getenv(envKey)
        ?: localProps.getProperty(propKey)
        ?: default
    return raw.trim()
}

fun escapeBuildConfigString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

val zegoAppId = configValue("zego.appId", "ZEGO_APP_ID", "0").toLongOrNull() ?: 0L
val zegoDebugAppSign = escapeBuildConfigString(configValue("zego.appSign", "ZEGO_APP_SIGN", ""))
val zegoTokenEndpoint = escapeBuildConfigString(configValue("zego.tokenEndpoint", "ZEGO_TOKEN_ENDPOINT", ""))

android {
    namespace = "com.securechat.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.securechat.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            buildConfigField("long", "ZEGO_APP_ID", "${zegoAppId}L")
            buildConfigField("String", "ZEGO_APP_SIGN", "\"$zegoDebugAppSign\"")
            buildConfigField("String", "ZEGO_TOKEN_ENDPOINT", "\"$zegoTokenEndpoint\"")
        }
        release {
            // Release builds authenticate Zego via short-lived tokens only; never embed AppSign.
            buildConfigField("long", "ZEGO_APP_ID", "${zegoAppId}L")
            buildConfigField("String", "ZEGO_APP_SIGN", "\"\"")
            buildConfigField("String", "ZEGO_TOKEN_ENDPOINT", "\"$zegoTokenEndpoint\"")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.messaging)
    implementation(libs.google.auth)

    implementation(libs.zego.uikit)

    implementation(libs.navigation.compose)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
