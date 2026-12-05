plugins {
    id("glide.kotlin.jvm")
    id("com.google.devtools.ksp")
}

dependencies {
    implementation(libs.kotlinpoet)
    implementation(project(":annotation"))
    implementation(libs.ksp.api)
    implementation(libs.autoservice.annotations)

    ksp(libs.ksp.autoservice)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlin.test)
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")
