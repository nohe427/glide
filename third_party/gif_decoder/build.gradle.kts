plugins {
    id("glide.android.library")
    id("glide.api.compat")
}

glideBase {
    enableDokka.set(false)
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.gifdecoder"
}

dependencies {
    implementation(libs.androidx.annotation)

    testImplementation(project(":testutil"))
    testImplementation(libs.androidx.annotation)
    testImplementation(libs.truth)
    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
    testImplementation(libs.robolectric)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")