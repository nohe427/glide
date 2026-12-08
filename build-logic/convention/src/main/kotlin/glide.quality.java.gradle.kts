import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.bumptech.glide.buildlogic.convention.GlideJavaQualityExtension
import com.bumptech.glide.buildlogic.convention.glideCatalogLibrary
import com.bumptech.glide.buildlogic.convention.glideCatalogVersion
import com.bumptech.glide.buildlogic.convention.glideDisableErrorProne
import java.io.File
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.plugins.quality.Checkstyle
import org.gradle.api.plugins.quality.CheckstyleExtension
import org.gradle.api.plugins.quality.Pmd
import org.gradle.api.plugins.quality.PmdExtension
import org.gradle.api.plugins.quality.TargetJdk
import org.gradle.api.tasks.compile.JavaCompile

val javaQualityExt =
  extensions.create("glideJavaQuality", GlideJavaQualityExtension::class.java).apply {
    enableErrorProne.convention(false)
    errorProneDisabledChecks.convention(emptyList())
    enablePmd.convention(false)
  }

pluginManager.apply("checkstyle")

extensions.configure(CheckstyleExtension::class.java) {
  toolVersion = "8.45.1"
  val rootDir = isolated.rootProject.projectDirectory
  val rootCheckstyleFile = rootDir.file("checkstyle.xml").asFile
  if (rootCheckstyleFile.isFile) {
    configFile = rootCheckstyleFile
  }
  configProperties["checkStyleConfigDir"] = rootDir.asFile
}

tasks.register<Checkstyle>("checkstyle") {
  source("src")
  include("**/*.java")
  exclude("**/gen/**")
  isIgnoreFailures = false
  // Empty classpath matches Glide's long-standing Checkstyle configuration.
  classpath = files()
}

tasks.matching { it.name == "check" }.configureEach {
  dependsOn("checkstyle")
}

run {
  val disableErrorProne = glideDisableErrorProne().get()
  val errorProneCoreLib = glideCatalogLibrary("errorprone-core")
  if (!disableErrorProne) {
    pluginManager.apply("net.ltgt.errorprone")
    dependencies {
      if (errorProneCoreLib != null) {
        add("errorprone", errorProneCoreLib)
      } else {
        add("errorprone", "com.google.errorprone:error_prone_core:2.36.0")
      }
    }
    val enableErrorProneProp = javaQualityExt.enableErrorProne
    val disabledChecksProp = javaQualityExt.errorProneDisabledChecks
    tasks.withType<JavaCompile>().configureEach {
      val enabled = enableErrorProneProp
      val disabled = disabledChecksProp
      options.errorprone {
        isEnabled.set(enabled)
        checks.putAll(
          disabled.map { checksList -> checksList.associateWith { CheckSeverity.OFF } }
        )
      }
    }
    pluginManager.withPlugin("com.android.library") {
      val androidComponents = extensions.getByType(LibraryAndroidComponentsExtension::class.java)
      androidComponents.finalizeDsl {
        if (enableErrorProneProp.get()) {
          if (errorProneCoreLib != null) {
            dependencies.add("annotationProcessor", errorProneCoreLib)
            dependencies.add("testAnnotationProcessor", errorProneCoreLib)
          } else {
            dependencies.add("annotationProcessor", "com.google.errorprone:error_prone_core:2.36.0")
            dependencies.add("testAnnotationProcessor", "com.google.errorprone:error_prone_core:2.36.0")
          }
        }
      }
    }
  }
}

pluginManager.withPlugin("com.android.library") {
  pluginManager.apply("pmd")

  val pmdVersion = glideCatalogVersion("pmd", "6.0.0")
  extensions.configure(PmdExtension::class.java) {
    toolVersion = pmdVersion
    // PMD 6.0.0's incremental FileAnalysisCache duplicates violations across runs and OOMs under Gradle 9.
    incrementalAnalysis.set(false)
    isIgnoreFailures = false
  }

  val enablePmdProp = javaQualityExt.enablePmd
  val ruleSetFileProp = javaQualityExt.pmdRuleSetFile
  val pmdClasspath = objects.fileCollection()
  val pmdSources = objects.fileCollection()
  val emptyListProvider = providers.provider { emptyList<File>() }

  val androidComponents = extensions.getByType(LibraryAndroidComponentsExtension::class.java)
  val bootClasspathProvider = androidComponents.sdkComponents.bootClasspath
  pmdClasspath.from(
    enablePmdProp.flatMap { enabled ->
      if (enabled) bootClasspathProvider else emptyListProvider
    }
  )

  androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val variantCompileClasspath = variant.compileClasspath
    pmdClasspath.from(
      enablePmdProp.map { enabled ->
        if (enabled) variantCompileClasspath else emptyList<File>()
      }
    )
    variant.sources.java?.static?.let { javaStaticSources ->
      pmdSources.from(
        enablePmdProp.flatMap { enabled ->
          if (enabled) javaStaticSources else emptyListProvider
        }
      )
    }
  }

  val pmdTask =
    tasks.register<Pmd>("pmd") {
      val enabledProp = enablePmdProp
      val ruleSetProp = ruleSetFileProp
      val emptyProvider = emptyListProvider
      group = "verification"
      description = "Runs PMD static analysis on release Java sources."
      onlyIf { enabledProp.get() }
      targetJdk = TargetJdk.VERSION_1_7
      ignoreFailures = false
      incrementalAnalysis.set(false)
      // If ruleSets is not empty, default rulesets override the custom ruleset file.
      ruleSets = emptyList()
      ruleSetFiles =
        files(
          enabledProp.flatMap { enabled ->
            if (enabled) ruleSetProp.map { listOf(it) } else emptyProvider
          }
        )
      source(pmdSources)
      val releaseClasses =
        enabledProp.flatMap { enabled ->
          if (enabled) {
            tasks.named("compileReleaseJavaWithJavac", JavaCompile::class.java).flatMap {
              it.destinationDirectory.map { dir -> listOf(dir) }
            }
          } else {
            emptyProvider
          }
        }
      classpath = pmdClasspath + files(releaseClasses)
      reports {
        xml.required.set(true)
        html.required.set(false)
      }
    }

  tasks.matching { it.name == "check" }.configureEach {
    dependsOn(pmdTask)
  }
}
