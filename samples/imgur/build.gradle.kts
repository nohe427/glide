import java.io.StringReader
import java.util.Properties

plugins {
    id("glide.android.application")
}

glideBase {
    warningsAsErrors.set(false)
    enableKtfmt.set(false)
}

fun readClientIdFromPropertiesText(text: String): String {
    if (text.isEmpty()) {
        return ""
    }
    val props = Properties()
    props.load(StringReader(text))
    return props.getProperty("imgur.clientId")?.trim()?.takeIf { it.isNotEmpty() }
        ?: props.getProperty("IMGUR_CLIENT_ID")?.trim()?.takeIf { it.isNotEmpty() }
        ?: ""
}

fun escapeJavaString(value: String): String =
    buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

val moduleLocalPropsClientId =
    providers
        .fileContents(layout.projectDirectory.file("local.properties"))
        .asText
        .map(::readClientIdFromPropertiesText)
        .orElse("")

val rootLocalPropsClientId =
    providers
        .fileContents(isolated.rootProject.projectDirectory.file("local.properties"))
        .asText
        .map(::readClientIdFromPropertiesText)
        .orElse("")

val imgurClientId =
    listOf(
            providers.gradleProperty("imgurClientId").orElse("").get().trim(),
            providers.environmentVariable("IMGUR_CLIENT_ID").orElse("").get().trim(),
            moduleLocalPropsClientId.get(),
            rootLocalPropsClientId.get(),
        )
        .firstOrNull { it.isNotEmpty() }
        ?: ""

android {
    namespace = "com.bumptech.glide.samples.imgur"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "IMGUR_CLIENT_ID", "\"${escapeJavaString(imgurClientId)}\"")
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
        }
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":library"))
    annotationProcessor(project(":annotation:compiler"))

    implementation(libs.dagger.runtime)
    implementation(libs.dagger.android)
    annotationProcessor(libs.dagger.compiler)
    annotationProcessor(libs.dagger.android.processor)

    implementation(libs.okhttp3)
    implementation(libs.retrofit.runtime)
    implementation(libs.retrofit.gson)
    implementation(libs.retrofit.rxjava)

    implementation(libs.rx.android)
    implementation(libs.rx.java)

    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.cardview)
    implementation(libs.androidx.recyclerview)

    // Fixes a compilation warning related to dagger, see
    // https://github.com/google/guava/issues/2721.
    compileOnly(libs.errorprone.annotations)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
}
