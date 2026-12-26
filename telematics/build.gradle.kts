// Copied from windsor-telematics (MIT, see LICENSE in this folder) at upstream commit
// 0e139201036cce1df1f218aaa8a65bfeed0e985f, plus a Kotlin port of mg-ismart-india-client's
// newer-server path (NewServer*.kt, MgClient.kt). Built with this repository's Kotlin version.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

group = "io.windsor.telematics"
version = "0.1.0-windsorcharge"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnitPlatform()
    // Live calls to MG never run in the default test task, whatever the environment holds.
    // Use `./gradlew :telematics:liveProbe` on purpose instead (see AGENTS.md, live-call rules).
    filter {
        excludeTestsMatching("*LiveProbe*")
        isFailOnNoMatchingTests = false
    }
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// One deliberate live check against MG: one login (or a saved session) and one status read
// (status + charging). Needs MG_PHONE and MG_PASSWORD in the environment and -PliveOk=yes.
tasks.register<JavaExec>("liveProbe") {
    group = "verification"
    description = "One live MG read with sanitized output. Needs owner approval (AGENTS.md)."
    dependsOn("testClasses")
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("io.windsor.telematics.MgLiveProbeKt")
    doFirst {
        if (project.findProperty("liveOk") != "yes") {
            throw GradleException("Refusing to call MG: pass -PliveOk=yes once the owner has approved this run.")
        }
    }
}
