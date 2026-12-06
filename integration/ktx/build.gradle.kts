import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("glide.android.library")
    id("glide.quality.kotlin")
    id("glide.api.compat")
    id("glide.dokka")
    id("glide.maven.publish")
}

glideApiCompat {
    enableMetalava.set(true)
    metalavaKotlinSourceLevel.set("1.9")
    japicmpExcludes.add(
        // GlideIntegrationKt only held Kotlin `internal` split-package helpers (absent from
        // Metalava public API) and was removed in favor of :library's
        // @RestrictTo(LIBRARY_GROUP) RequestBuilderInternalBridge; Kotlin compiles
        // top-level `internal` functions to a public JVM facade class which japicmp flags without
        // Kotlin metadata awareness.
        "com.bumptech.glide.GlideIntegrationKt"
    )
}

android {
    namespace = "com.bumptech.glide.integration.ktx"

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes { getByName("release") { isMinifyEnabled = false } }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
    }
}

// Enable strict mode, but exclude tests.
tasks.withType(KotlinCompile::class.java).configureEach {
    if (!name.contains("Test")) {
        compilerOptions.freeCompilerArgs.add("-Xexplicit-api=strict")
    }
}

dependencies {
    api(project(":library"))
    api(libs.coroutines.core)

    testImplementation(libs.androidx.espresso)
    testImplementation(libs.androidx.espresso.idling)
    testImplementation(libs.androidx.test.ktx)
    testImplementation(libs.kotlin.junit)
    testImplementation(libs.androidx.test.ktx.junit)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.runner)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.truth)

    androidTestImplementation(libs.androidx.junit)
}
