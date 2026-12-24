plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.intuition.szscooter"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.intuition.szscooter"
        minSdk = 31
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1"
    }
    // Every build is signed with this Mac's debug key, the key the other SZ apps use.
    signingConfigs {
        create("sz") {
            storeFile = file(System.getProperty("user.home") + "/.android/debug.keystore")
            storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("sz") }
        release {
            signingConfig = signingConfigs.getByName("sz")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { buildConfig = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.17.0")
}
