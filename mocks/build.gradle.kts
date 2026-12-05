plugins {
    id("glide.android.library")
}

android {
    namespace = "com.bumptech.glide.mocks"
}

dependencies {
    implementation(project(":library"))
    implementation(libs.androidx.annotation)
    implementation(libs.guava)
    implementation(libs.mockito.core)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")