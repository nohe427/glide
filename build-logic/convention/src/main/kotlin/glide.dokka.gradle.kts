import org.jetbrains.dokka.gradle.DokkaExtension
import org.jetbrains.dokka.gradle.engine.plugins.DokkaHtmlPluginParameters

plugins {
  id("org.jetbrains.dokka")
}

run {
  val rootProjectDir = isolated.rootProject.projectDirectory
  val logoStylesFile = rootProjectDir.file("static/logo-styles.css").asFile
  val logoIconFile = rootProjectDir.file("static/logo-icon.svg").asFile
  val circleLogoFile = rootProjectDir.file("static/glide_circle_logo.png").asFile

  extensions.configure(DokkaExtension::class.java) {
    pluginsConfiguration.named("html", DokkaHtmlPluginParameters::class.java) {
      if (logoStylesFile.isFile) {
        customStyleSheets.from(logoStylesFile)
      }
      if (logoIconFile.isFile) {
        customAssets.from(logoIconFile)
      }
      if (circleLogoFile.isFile) {
        customAssets.from(circleLogoFile)
      }
    }
  }

  // Work around upstream Dokka 2.3.0 standalone Kotlin Analysis API missing extension point
  // `com.intellij.java.expressionTypeNullabilityPatcher` when parsing Java conditional field
  // initializers (e.g. SingleRequest.java) while keeping Dokka 2.3.0 engine for KMP (wasmJs)
  // modules and root Dokka v2 HTML aggregation.
  listOf("com.android.library", "java-library", "java").forEach { javaPluginId ->
    pluginManager.withPlugin(javaPluginId) {
      extensions.configure(DokkaExtension::class.java) {
        dokkaEngineVersion.set("2.2.0")
      }
    }
  }
}
