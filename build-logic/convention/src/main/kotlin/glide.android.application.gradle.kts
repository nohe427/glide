import com.android.build.api.dsl.ApplicationExtension
import com.bumptech.glide.buildlogic.convention.glideCatalogLibrary
import com.bumptech.glide.buildlogic.convention.glideCatalogVersionInt
import org.gradle.api.JavaVersion

plugins {
  id("com.android.application")
  id("glide.base")
}

private val defaultCompileSdk = glideCatalogVersionInt("compile-sdk-version", 37)
private val defaultMinSdk = glideCatalogVersionInt("min-sdk-version", 23)
private val kotlinBomProvider = glideCatalogLibrary("kotlin-bom")

extensions.configure(ApplicationExtension::class.java) {
  compileSdk = defaultCompileSdk

  defaultConfig {
    minSdk = defaultMinSdk
  }

  lint {
    warningsAsErrors = true
    quiet = true
    abortOnError = true
    disable +=
      setOf(
        "AndroidGradlePluginVersion",
        "GradleDependency",
        "ExpiredTargetSdkVersion",
        "SimilarGradleDependency",
      )
  }

  buildFeatures {
    buildConfig = false
  }

  buildTypes {
    release {
      signingConfig = signingConfigs.getByName("debug")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }
}

dependencies {
  // Hack around some version mismatches: https://stackoverflow.com/questions/75263047/duplicate-class-in-kotlin-android
  if (kotlinBomProvider != null) {
    add("implementation", platform(kotlinBomProvider))
  } else {
    add("implementation", platform("org.jetbrains.kotlin:kotlin-bom:2.4.20"))
  }
}
