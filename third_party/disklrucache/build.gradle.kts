plugins {
    id("glide.android.library")
    id("glide.api.compat")
    id("glide.dokka")
    id("glide.maven.publish")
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