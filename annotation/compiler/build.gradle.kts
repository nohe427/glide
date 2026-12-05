plugins {
    id("glide.java.library")
}

glideBase {
    enableDokka.set(false)
    enableKtfmt.set(false)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(libs.javapoet)
    implementation(libs.guava)

    compileOnly(libs.autoservice)
    compileOnly(libs.findbugs.jsr305)

    implementation(project(":annotation"))
    annotationProcessor(libs.autoservice)
}

tasks.withType<Javadoc>().configureEach {
    isFailOnError = false
}

apply(from = "${rootProject.projectDir}/scripts/upload.gradle.kts")