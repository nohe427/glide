plugins {
    id("glide.kotlin.jvm")
    id("com.google.devtools.ksp")
    id("glide.dokka")
    id("glide.maven.publish")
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
