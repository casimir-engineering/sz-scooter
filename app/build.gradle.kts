plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
// To try the updater against a server of one's own: -PupdateBase=http://10.0.2.2:8099/ -PtestBuild=5. Never for releases.
val testBase = providers.gradleProperty("updateBase").orNull
val testBuild = providers.gradleProperty("testBuild").orNull
android {
    namespace = "com.intuition.szscooter"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.intuition.szscooter"
        minSdk = 31
        targetSdk = 35
        versionCode = (testBuild ?: "9").toInt()
        versionName = if (testBuild == null) "0.7.1" else "0.7.1.$testBuild"
        // 64 and 32 bit phones; the emulators here are 64 bit ARM too.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        buildConfigField("String", "UPDATE_BASE", "\"${testBase ?: "https://github.com/casimir-engineering/sz-scooter/releases/latest/download/"}\"")
        buildConfigField("boolean", "UPDATE_TEST", "${testBase != null}")
        // The public half of the key that signs releases, updates/release-public.pem.
        buildConfigField("String", "UPDATE_KEY", "\"MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEFx1d+RIf4W/YHXzAm4J/ngkc6wlFJhpVd59Pc8OT6rDXW5ouFGiQqPC+7vitycjypCKgJQQl4tP6BB3FXsObRg==\"")
        manifestPlaceholders["cleartext"] = "${testBase != null}"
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
    // Packed inside the file: less than half the download, for a little more room on the phone.
    packaging { jniLibs { useLegacyPackaging = true } }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.maplibre.gl:android-sdk:13.8.1")
}
