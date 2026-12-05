import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.bumptech.glide.buildlogic.convention.BASE_JAPICMP_EXCLUDES
import com.bumptech.glide.buildlogic.convention.CheckMetalavaApiTask
import com.bumptech.glide.buildlogic.convention.GlideApiCompatExtension
import com.bumptech.glide.buildlogic.convention.INTERNAL_GLIDE_API_ANNOTATION
import com.bumptech.glide.buildlogic.convention.JapicmpCheckTask
import com.bumptech.glide.buildlogic.convention.MetalavaApiBaseTask
import com.bumptech.glide.buildlogic.convention.RESTRICT_TO_ANNOTATION
import com.bumptech.glide.buildlogic.convention.UpdateMetalavaApiTask
import com.bumptech.glide.buildlogic.convention.glideCatalogLibrary
import com.bumptech.glide.buildlogic.convention.resolveModuleProperty
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.bundling.Jar

val apiCompatExt =
  extensions.create("glideApiCompat", GlideApiCompatExtension::class.java).apply {
    enableMetalava.convention(false)
    japicmpExcludes.convention(emptyList())
    hideAnnotations.convention(listOf(INTERNAL_GLIDE_API_ANNOTATION, RESTRICT_TO_ANNOTATION))
    metalavaJavaSourceLevel.convention("1.8")
    signatureFile.convention(layout.projectDirectory.file("api/current.txt"))
  }

val abiJapicmpTool =
  configurations.create("abiJapicmpTool").apply {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
      attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
      attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
      attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
      attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
      attribute(
        TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
        objects.named(TargetJvmEnvironment.STANDARD_JVM),
      )
    }
  }

val abiMetalavaTool =
  configurations.create("abiMetalavaTool").apply {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
      attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
      attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
      attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
      attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
      attribute(
        TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
        objects.named(TargetJvmEnvironment.STANDARD_JVM),
      )
    }
  }

run {
  val japicmpLib = glideCatalogLibrary("japicmp")
  val metalavaLib = glideCatalogLibrary("metalava")
  dependencies {
    if (japicmpLib != null) {
      add(abiJapicmpTool.name, japicmpLib)
    } else {
      add(abiJapicmpTool.name, "com.github.siom79.japicmp:japicmp:0.28.0")
    }
    if (metalavaLib != null) {
      add(abiMetalavaTool.name, metalavaLib)
    } else {
      add(abiMetalavaTool.name, "com.android.tools.metalava:metalava:1.0.0-alpha16")
    }
  }
}

fun requiredModuleProperty(key: String): String =
  resolveModuleProperty(key).get().takeIf { it.isNotBlank() }
    ?: throw GradleException("Missing required property '$key' for project $path")

val baselineCoord =
  "${requiredModuleProperty("GROUP")}:${requiredModuleProperty("POM_ARTIFACT_ID")}:${requiredModuleProperty("VERSION_NAME")}"

val abiBaselineArchive =
  configurations.create("abiBaselineArchive").apply {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
    attributes {
      attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
      attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
    }
  }

val abiBaselineClasspath =
  configurations.create("abiBaselineClasspath").apply {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = true
    attributes {
      attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
      attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
    }
  }

dependencies {
  add(abiBaselineArchive.name, baselineCoord)
  add(abiBaselineClasspath.name, baselineCoord)
}

run {
  val currentModulePath = path
  val coord = baselineCoord
  val enableMetalavaProp = apiCompatExt.enableMetalava
  val japicmpExcludesProp = apiCompatExt.japicmpExcludes
  val hideAnnotationsProp = apiCompatExt.hideAnnotations
  val signatureFileProp = apiCompatExt.signatureFile
  val javaLevelProp = apiCompatExt.metalavaJavaSourceLevel
  val kotlinLevelProp = apiCompatExt.metalavaKotlinSourceLevel
  val emptyFilesProvider = providers.provider { emptyList<File>() }
  val japicmpToolConfig = abiJapicmpTool
  val metalavaToolConfig = abiMetalavaTool
  val baselineArchiveConfig = abiBaselineArchive
  val baselineClasspathConfig = abiBaselineClasspath

  fun registerJapicmpAndMetalavaTasks(
    configureJapicmp: JapicmpCheckTask.() -> Unit,
    configureMetalava: MetalavaApiBaseTask.() -> Unit,
  ) {
    val japicmpTask =
      tasks.register("japicmpCheck", JapicmpCheckTask::class.java) {
        group = "verification"
        description = "Checks binary ABI compatibility of $currentModulePath against $coord"
        japicmpClasspath.from(japicmpToolConfig)
        baselineArtifacts.from(baselineArchiveConfig)
        oldClasspath.from(baselineClasspathConfig)
        accessModifier.set("protected")
        excludes.set(
          japicmpExcludesProp.map { extra -> (BASE_JAPICMP_EXCLUDES + extra).distinct() }
        )
        ignoreMissingClasses.set(true)
        modulePath.set(currentModulePath)
        baselineCoordinate.set(coord)
        reportFile.set(layout.buildDirectory.file("reports/abi-compat/japicmp.txt"))
        scratchDir.set(layout.buildDirectory.dir("tmp/japicmp"))
        configureJapicmp()
      }

    val updateTask =
      tasks.register("updateApi", UpdateMetalavaApiTask::class.java) {
        val enabled = enableMetalavaProp
        group = "verification"
        description = "Generates api/current.txt for $currentModulePath using Metalava"
        onlyIf { enabled.get() }
        metalavaClasspath.from(metalavaToolConfig)
        hideAnnotations.set(hideAnnotationsProp)
        signatureFormat.set("4.0")
        modulePath.set(currentModulePath)
        apiFile.set(signatureFileProp)
        javaSourceLevel.set(javaLevelProp)
        kotlinSourceLevel.set(kotlinLevelProp)
        configureMetalava()
      }

    val checkTask =
      tasks.register("checkApi", CheckMetalavaApiTask::class.java) {
        val enabled = enableMetalavaProp
        group = "verification"
        description = "Verifies $currentModulePath against api/current.txt using Metalava"
        onlyIf { enabled.get() }
        metalavaClasspath.from(metalavaToolConfig)
        hideAnnotations.set(hideAnnotationsProp)
        signatureFormat.set("4.0")
        modulePath.set(currentModulePath)
        expectedApiFile.set(signatureFileProp)
        generatedApiFile.set(layout.buildDirectory.file("reports/abi-compat/metalava-current.txt"))
        javaSourceLevel.set(javaLevelProp)
        kotlinSourceLevel.set(kotlinLevelProp)
        mustRunAfter(updateTask)
        configureMetalava()
      }

    tasks.register("apiCheck") {
      group = "verification"
      description =
        "Runs API signature (Metalava) and binary ABI (japicmp) compatibility checks for $currentModulePath"
      dependsOn(japicmpTask, checkTask)
    }
  }

  pluginManager.withPlugin("com.android.library") {
    val androidComponents = extensions.getByType(LibraryAndroidComponentsExtension::class.java)
    val bootClasspathProvider = androidComponents.sdkComponents.bootClasspath
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
      val aarFileProvider = variant.artifacts.get(SingleArtifact.AAR)
      val variantCompileClasspath = variant.compileClasspath
      val javaStaticSources = variant.sources.java?.static
      val kotlinStaticSources = variant.sources.kotlin?.static

      registerJapicmpAndMetalavaTasks(
        configureJapicmp = {
          currentArtifact.set(aarFileProvider)
          oldClasspath.from(bootClasspathProvider)
          newClasspath.from(bootClasspathProvider)
          newClasspath.from(variantCompileClasspath)
        },
        configureMetalava = {
          javaStaticSources?.let { javaSrc ->
            sourceDirs.from(
              enableMetalavaProp.flatMap { enabled ->
                if (enabled) javaSrc else emptyFilesProvider
              }
            )
          }
          kotlinStaticSources?.let { ktSrc ->
            sourceDirs.from(
              enableMetalavaProp.flatMap { enabled ->
                if (enabled) ktSrc else emptyFilesProvider
              }
            )
          }
          compileClasspath.from(
            enableMetalavaProp.map { enabled ->
              if (enabled) variantCompileClasspath else emptyList<File>()
            }
          )
          bootClasspath.from(
            enableMetalavaProp.flatMap { enabled ->
              if (enabled) bootClasspathProvider else emptyFilesProvider
            }
          )
        },
      )
    }
  }

  pluginManager.withPlugin("java-library") {
    val jarTask = tasks.named("jar", Jar::class.java)
    val javaExt = extensions.getByType(JavaPluginExtension::class.java)
    val mainSourceSet = javaExt.sourceSets.getByName("main")
    val javaHomeProvider = providers.systemProperty("java.home")

    registerJapicmpAndMetalavaTasks(
      configureJapicmp = {
        currentArtifact.set(jarTask.flatMap { it.archiveFile })
        newClasspath.from(mainSourceSet.compileClasspath)
      },
      configureMetalava = {
        sourceDirs.from(
          enableMetalavaProp.map { enabled ->
            if (enabled) mainSourceSet.java.srcDirs else emptyList<File>()
          }
        )
        compileClasspath.from(
          enableMetalavaProp.map { enabled ->
            if (enabled) mainSourceSet.compileClasspath else emptyList<File>()
          }
        )
        jdkHome.set(javaHomeProvider)
      },
    )
  }
}
