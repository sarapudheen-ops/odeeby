// :core:obd — pure Kotlin, no Android dependencies.
// All protocol knowledge lives here: ELM/STN presets, command model, framing.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}

// The JSON schemas are checked in at the repository root; the tests validate
// the self-test report against the same file the garage tooling will use.
sourceSets {
    test {
        resources.srcDir(rootProject.file("schemas"))
    }
}
