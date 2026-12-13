plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "tv.streamhub.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "tv.streamhub.app"
        minSdk = 23
        targetSdk = 35
        versionCode = 24
        versionName = "1.3.0"
        resourceConfigurations += listOf("ru", "en")
    }

    val releaseKeystorePath = System.getenv("SIGNING_KEYSTORE_PATH")
    val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() && file(releaseKeystorePath).exists()
    val requireReleaseSigning = System.getenv("REQUIRE_RELEASE_SIGNING") == "true"
    if (requireReleaseSigning && !hasReleaseSigning) {
        throw GradleException(
            "Release signing keystore is required when REQUIRE_RELEASE_SIGNING=true " +
                "(configure SIGNING_KEYSTORE_PATH / KEYSTORE_BASE64).",
        )
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("SIGNING_KEY_ALIAS").orEmpty()
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD").orEmpty()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "org/fusesource/jansi/**",
            )
        }
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(
        rootProject.layout.projectDirectory.file("config/compose_stability.conf"),
    )
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:storage"))
    implementation(project(":core:network"))
    implementation(project(":core:player"))
    implementation(project(":core:emotes"))
    implementation(project(":core:chat-ui"))
    implementation(project(":provider:vkvideo"))
    implementation(project(":provider:twitch"))
    implementation(project(":provider:kick"))
    implementation(project(":feature:companion"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.tv.material)
    implementation(libs.androidx.tvprovider)
    implementation(libs.androidx.profileinstaller)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
