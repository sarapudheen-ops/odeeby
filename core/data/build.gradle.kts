// :core:data — Room user data, DataStore settings, import/export, vehicle catalog.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

// Robolectric normally downloads the Android SDK jar from Maven Central during the test run,
// which fails on flaky networks. Resolving it through Gradle instead keeps the download inside
// the build (with retries and caching) and hands the jar to Robolectric from disk.
val robolectricSdkJars by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdk")

val copyRobolectricSdk = tasks.register<Copy>("copyRobolectricSdkJars") {
    from(robolectricSdkJars)
    into(robolectricSdkDir)
}

android {
    namespace = "com.odeeby.core.data"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.datastore.preferences)
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    robolectricSdkJars("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
}

tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricSdk)
    systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
    // Library-module unit tests run outside an APK, so the bundled catalog asset is handed to
    // them from disk instead. `CatalogAssetInstaller` reads this property and nothing else.
    systemProperty("odeeby.catalog.asset", file("src/main/assets/vehicle_catalog.db.gz").absolutePath)
}
