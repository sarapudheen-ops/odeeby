// :core:simulator — fake vLinker MC+ adapter and simulated ECUs for tests.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core:obd"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.jsonschema)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Exercise the exported documents against the same schemas as garage tooling.
sourceSets {
    test {
        resources.srcDir(rootProject.file("schemas"))
    }
}
