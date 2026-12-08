plugins {
    id("glide.android.library")
    id("glide.api.compat")
    id("glide.dokka")
    id("glide.maven.publish")
}

android {
    namespace = "com.bumptech.glide.integration.recyclerview"
}


dependencies {
    implementation(project(":library"))
    compileOnly(libs.androidx.recyclerview)
    compileOnly(libs.androidx.fragment)

    testImplementation(libs.androidx.recyclerview)
    testImplementation(libs.androidx.fragment)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.mockito.core)
    testImplementation(libs.robolectric)
}