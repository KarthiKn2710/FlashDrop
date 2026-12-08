import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.flashdrop.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.flashdrop.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 9
        versionName = "1.3.0"
    }

    // Release signing reads keystore.properties (git-ignored). Without it the release build is
    // left unsigned, so the key never has to live in the repository.
    val keystoreProperties = Properties().apply {
        val file = rootProject.file("keystore.properties")
        if (file.exists()) file.inputStream().use { load(it) }
    }
    signingConfigs {
        if (keystoreProperties.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // A second installable copy (com.flashdrop.android.peer) so two "devices" can be
        // exercised against each other on a single emulator or phone during development.
        create("peer") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".peer"
            matchingFallbacks += "debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:security"))
    implementation(project(":domain"))
    implementation(project(":data"))
    implementation(project(":protocol"))
    implementation(project(":connectivity:api"))
    implementation(project(":connectivity:lan"))
    implementation(project(":connectivity:tls"))
    implementation(project(":connectivity:wifip2p"))
    implementation(project(":connectivity:aware"))
    implementation(project(":connectivity:nearby"))
    implementation(project(":storage"))
    implementation(project(":service"))
    implementation(project(":feature:home"))
    implementation(project(":feature:send"))
    implementation(project(":feature:transfer"))
    implementation(project(":feature:history"))
    implementation(project(":feature:settings"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.google.hilt.android)
    ksp(libs.google.hilt.compiler)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)
}
