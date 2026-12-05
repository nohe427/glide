plugins {
    id("glide.android.library")
    id("glide.api.compat")
}

glideBase {
    warningsAsErrors.set(false)
    enableDokka.set(false)
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.integration.gifencoder"

    sourceSets {
        getByName("main") {
            java.directories.addAll(listOf("src/main/java", "../../third_party/gif_encoder/src/main/java"))
        }
    }
}

dependencies {
    implementation(project(":library"))

    testImplementation(project(":testutil"))
    testImplementation(libs.truth)
    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.runner)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")