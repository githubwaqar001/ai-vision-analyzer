// Pure Kotlin engine: detection decoding, tracking, movement, interaction, statistics and report writers.
// ONNX Runtime and OpenCV are compile-only here; the app supplies the Android builds and tests use desktop builds.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    compileOnly(libs.onnxruntime.jvm)
    compileOnly(libs.opencv.desktop)
    testImplementation(libs.onnxruntime.jvm)
    testImplementation(libs.opencv.desktop)
    testImplementation(libs.junit)
}

tasks.test {
    systemProperty("models.dir", rootProject.file("app/src/main/assets/models").absolutePath)
    systemProperty("testdata.dir", rootProject.file("testdata").absolutePath)
    maxHeapSize = "2g"
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
