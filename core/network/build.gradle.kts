plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "tv.streamhub.core.network"
    compileSdk = 35

    defaultConfig {
        minSdk = 23
        val twitchClientId = (findProperty("STREAMHUB_TWITCH_CLIENT_ID") as String?)
            ?: System.getenv("STREAMHUB_TWITCH_CLIENT_ID")
            ?: ""
        val kickClientId = (findProperty("STREAMHUB_KICK_CLIENT_ID") as String?)
            ?: System.getenv("STREAMHUB_KICK_CLIENT_ID")
            ?: ""
        val vkClientId = (findProperty("STREAMHUB_VK_CLIENT_ID") as String?)
            ?: System.getenv("STREAMHUB_VK_CLIENT_ID")
            ?: ""
        buildConfigField("String", "TWITCH_PUBLIC_CLIENT_ID", "\"${twitchClientId.trim()}\"")
        buildConfigField("String", "KICK_PUBLIC_CLIENT_ID", "\"${kickClientId.trim()}\"")
        buildConfigField("String", "VK_ID_PUBLIC_CLIENT_ID", "\"${vkClientId.trim()}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    api(project(":core:domain"))
    api(libs.okhttp)
    implementation(libs.okhttp.dnsoverhttps)
    implementation(libs.okhttp.logging)
    api(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
