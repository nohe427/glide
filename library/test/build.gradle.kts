import org.gradle.api.JavaVersion
import org.gradle.api.tasks.compile.JavaCompile

plugins {
    id("glide.android.library")
}

glideBase {
    enableDokka.set(false)
    enableKtfmt.set(false)
}

tasks.withType<JavaCompile>().configureEach {
    options.setFork(true)
}

android {
    testOptions.unitTests.all { testTask ->
        testTask.maxParallelForks = if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") 1 else 2
    }

    namespace = "com.bumptech.glide.test"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    sourceSets {
        getByName("androidTest") {
            resources.directories.add("../../exifsamples")
        }
        getByName("test") {
            resources.directories.add("../../exifsamples")
        }
    }
}

dependencies {
    testImplementation(libs.androidx.appcompat)
    testImplementation(project(":library"))
    testImplementation(project(":mocks"))
    testImplementation(project(":testutil"))
    testImplementation(libs.guava.testlib)
    testImplementation(libs.truth)
    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.test.parameter.injector)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.runner)
}

tasks.matching {
    it.name == "lint" ||
        it.name == "compileReleaseJavaWithJavac" ||
        it.name == "compileDebugJavaWithJavac"
}.configureEach {
    enabled = false
}