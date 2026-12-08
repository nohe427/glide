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
import org.gradle.api.artifacts.Dependency
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.RegularFile
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.bundling.Jar

val abiBaselineVersionProp = resolveModuleProperty("ABI_BASELINE_VERSION")
val versionNameProp = resolveModuleProperty("VERSION_NAME")
val groupProp = resolveModuleProperty("GROUP")
val artifactIdProp = resolveModuleProperty("POM_ARTIFACT_ID")

val apiCompatExt =
  extensions.create("glideApiCompat", GlideApiCompatExtension::class.java).apply {
    enableJapicmp.convention(true)
    enableMetalava.convention(false)
    baselineVersion.convention(abiBaselineVersionProp)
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

val currentModulePath = path

val effectiveBaselineVersionProp: Provider<String> =
  apiCompatExt.baselineVersion
    .orElse("")
    .zip(versionNameProp) { configured, versionName ->
      configured.trim().ifEmpty { versionName.trim() }
    }

val japicmpSkipReasonProp: Provider<String> =
  apiCompatExt.enableJapicmp.zip(effectiveBaselineVersionProp) { enabled, baseline ->
    when {
      !enabled -> "glideApiCompat.enableJapicmp is false"
      baseline.equals("none", ignoreCase = true) -> "ABI_BASELINE_VERSION is 'none'"
      else -> ""
    }
  }

val japicmpEnabledProp: Provider<Boolean> = japicmpSkipReasonProp.map { it.isEmpty() }

fun requireBaselineProp(value: String, label: String): String =
  value.takeIf { it.isNotBlank() }
    ?: throw GradleException("Missing required property $label for project $currentModulePath")

val baselineCoordProvider: Provider<String> =
  japicmpEnabledProp.zip(
    groupProp.zip(artifactIdProp) { g, a -> g to a }.zip(effectiveBaselineVersionProp) {
      (g, a),
      v ->
      Triple(g, a, v)
    }
  ) { enabled, (g, a, v) ->
    if (!enabled) {
      "none"
    } else {
      val groupValue = requireBaselineProp(g, "'GROUP'")
      val artifactIdValue = requireBaselineProp(a, "'POM_ARTIFACT_ID'")
      val versionValue = requireBaselineProp(v, "'VERSION_NAME' (or 'ABI_BASELINE_VERSION')")
      "$groupValue:$artifactIdValue:$versionValue"
    }
  }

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

run {
  // Wire baseline dependencies lazily so module glideApiCompat { ... } overrides apply before resolution.
  val dependencyHandler = dependencies
  val baselineDependenciesProvider: Provider<List<Dependency>> =
    japicmpEnabledProp.zip(baselineCoordProvider) { enabled, coord ->
      if (enabled) listOf(dependencyHandler.create(coord)) else emptyList()
    }
  abiBaselineArchive.dependencies.addAllLater(baselineDependenciesProvider)
  abiBaselineClasspath.dependencies.addAllLater(baselineDependenciesProvider)
}

run {
  val enableMetalavaProp = apiCompatExt.enableMetalava
  val japicmpExcludesProp = apiCompatExt.japicmpExcludes
  val hideAnnotationsProp = apiCompatExt.hideAnnotations
  val signatureFileProp = apiCompatExt.signatureFile
  val javaLevelProp = apiCompatExt.metalavaJavaSourceLevel
  val kotlinLevelProp = apiCompatExt.metalavaKotlinSourceLevel
  val emptyRegularFileProvider: Provider<RegularFile> =
    layout.buildDirectory.file("tmp/japicmp/disabled").filter { false }
  val japicmpToolConfig = abiJapicmpTool
  val metalavaToolConfig = abiMetalavaTool
  val baselineArchiveConfig = abiBaselineArchive
  val baselineClasspathConfig = abiBaselineClasspath

  fun registerJapicmpAndMetalavaTasks(
    configureJapicmp: JapicmpCheckTask.(Provider<Boolean>, Provider<RegularFile>) -> Unit,
    configureMetalava: MetalavaApiBaseTask.() -> Unit,
  ) {
    val japicmpTask =
      tasks.register("japicmpCheck", JapicmpCheckTask::class.java) {
        val enabledProp = japicmpEnabledProp
        val skipReason = japicmpSkipReasonProp
        val modPath = currentModulePath
        group = "verification"
        description =
          "Checks binary ABI compatibility of $modPath against its configured baseline artifact"
        onlyIf("Disabled when glideApiCompat.enableJapicmp=false or ABI_BASELINE_VERSION=none") {
          task ->
          val enabled = enabledProp.get()
          if (!enabled) {
            val reason = skipReason.get().ifEmpty { "disabled" }
            task.logger.lifecycle("Skipping japicmpCheck for $modPath ($reason)")
          }
          enabled
        }
        japicmpClasspath.from(japicmpToolConfig)
        baselineArtifacts.from(baselineArchiveConfig)
        oldClasspath.from(baselineClasspathConfig)
        accessModifier.set("protected")
        excludes.set(
          japicmpExcludesProp.map { extra -> (BASE_JAPICMP_EXCLUDES + extra).distinct() }
        )
        ignoreMissingClasses.set(true)
        modulePath.set(modPath)
        baselineCoordinate.set(baselineCoordProvider)
        reportFile.set(layout.buildDirectory.file("reports/abi-compat/japicmp.txt"))
        scratchDir.set(layout.buildDirectory.dir("tmp/japicmp"))
        configureJapicmp(enabledProp, emptyRegularFileProvider)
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
        // Separate path string from optional existing file so Gradle does not reject missing api/current.txt before check() runs.
        expectedApiPath.set(signatureFileProp.map { it.asFile.absolutePath })
        existingExpectedApiFile.set(signatureFileProp.filter { it.asFile.isFile })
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

  fun Provider<Boolean>.whenEnabledFile(
    provider: Provider<RegularFile>,
    fallback: Provider<RegularFile>,
  ): Provider<RegularFile> = flatMap { enabled -> if (enabled) provider else fallback }

  fun <T : Any> Provider<Boolean>.whenEnabledCollection(
    provider: Provider<out Collection<T>>
  ): Provider<Collection<T>> =
    flatMap { enabled -> if (enabled) provider else providers.provider { emptyList() } }

  fun Provider<Boolean>.filesWhenEnabled(files: Iterable<File>): Provider<Iterable<File>> =
    map { enabled -> if (enabled) files else emptyList() }

  pluginManager.withPlugin("com.android.library") {
    val androidComponents = extensions.getByType(LibraryAndroidComponentsExtension::class.java)
    val bootClasspathProvider = androidComponents.sdkComponents.bootClasspath
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
      val aarFileProvider = variant.artifacts.get(SingleArtifact.AAR)
      val variantCompileClasspath = variant.compileClasspath
      val javaStaticSources = variant.sources.java?.static
      val kotlinStaticSources = variant.sources.kotlin?.static

      registerJapicmpAndMetalavaTasks(
        configureJapicmp = { enabledProp, absentFile ->
          currentArtifact.set(enabledProp.whenEnabledFile(aarFileProvider, absentFile))
          oldClasspath.from(enabledProp.whenEnabledCollection(bootClasspathProvider))
          newClasspath.from(enabledProp.whenEnabledCollection(bootClasspathProvider))
          newClasspath.from(enabledProp.filesWhenEnabled(variantCompileClasspath))
        },
        configureMetalava = {
          javaStaticSources?.let { javaSrc ->
            sourceDirs.from(enableMetalavaProp.whenEnabledCollection(javaSrc))
          }
          kotlinStaticSources?.let { ktSrc ->
            sourceDirs.from(enableMetalavaProp.whenEnabledCollection(ktSrc))
          }
          compileClasspath.from(enableMetalavaProp.filesWhenEnabled(variantCompileClasspath))
          bootClasspath.from(enableMetalavaProp.whenEnabledCollection(bootClasspathProvider))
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
      configureJapicmp = { enabledProp, absentFile ->
        currentArtifact.set(
          enabledProp.whenEnabledFile(jarTask.flatMap { it.archiveFile }, absentFile)
        )
        newClasspath.from(enabledProp.filesWhenEnabled(mainSourceSet.compileClasspath))
      },
      configureMetalava = {
        sourceDirs.from(enableMetalavaProp.filesWhenEnabled(mainSourceSet.java.srcDirs))
        compileClasspath.from(enableMetalavaProp.filesWhenEnabled(mainSourceSet.compileClasspath))
        jdkHome.set(javaHomeProvider)
      },
    )
  }
}
