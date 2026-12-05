import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import com.bumptech.glide.buildlogic.convention.glideCatalogVersionInt
import org.gradle.api.plugins.ExtensionAware

plugins {
  id("org.jetbrains.kotlin.multiplatform")
  id("com.android.kotlin.multiplatform.library")
  id("glide.base")
}

private val defaultCompileSdk = glideCatalogVersionInt("compile-sdk-version", 37)
private val defaultMinSdk = glideCatalogVersionInt("min-sdk-version", 23)

kotlin {
  (this as ExtensionAware).extensions.configure(KotlinMultiplatformAndroidLibraryTarget::class.java) {
    compileSdk = defaultCompileSdk
    minSdk = defaultMinSdk
    lint {
      warningsAsErrors = true
      quiet = true
      // Caught by the violations plugin.
      abortOnError = false
    }
  }
}
