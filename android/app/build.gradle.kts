import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Supply both public registration values together. There is no mobile client secret.
val signInClient = providers.gradleProperty("skyphoneChatGptClientId").orNull.orEmpty()
val signInRedirect = providers.gradleProperty("skyphoneChatGptRedirect").orNull.orEmpty()
val callback = URI(signInRedirect)
require(signInClient.isEmpty() && signInRedirect.isEmpty() ||
    signInClient.matches(Regex("[A-Za-z0-9._-]+")) &&
    callback.scheme == "https" && callback.host != null && callback.host == callback.host.lowercase() &&
    callback.rawPath == "/oauth/android/callback" &&
    signInRedirect == "https://${callback.host}${callback.rawPath}")

android {
    buildFeatures { buildConfig = true }
    namespace = "com.skyphone.overlay"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.skyphone.overlay"
        buildConfigField("String", "CHATGPT_CLIENT_ID", "\"$signInClient\"")
        buildConfigField("String", "CHATGPT_REDIRECT", "\"$signInRedirect\"")
        manifestPlaceholders["loginEnabled"] = signInClient.isNotEmpty()
        manifestPlaceholders["loginHost"] = callback.host ?: "unconfigured.invalid"
        manifestPlaceholders["loginPath"] = callback.path.ifEmpty { "/disabled" }
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.getstream:stream-webrtc-android:1.3.10")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
