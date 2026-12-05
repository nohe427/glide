plugins {
    id("glide.android.library")
    id("glide.api.compat")
}

checkstyle {
    toolVersion = "6.19"
    configFile = file("checkstyle.xml")
}

android {
    namespace = "com.bumptech.glide.disklrucache"
}

dependencies {
    implementation(libs.androidx.annotation)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

val uploaderScript = "${rootProject.projectDir}/scripts/upload.gradle.kts"

if (file(uploaderScript).exists()) {
    apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")
}