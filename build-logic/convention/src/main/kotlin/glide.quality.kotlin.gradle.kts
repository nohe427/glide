import com.bumptech.glide.buildlogic.convention.GlideBaseExtension
import com.bumptech.glide.buildlogic.convention.GlideKotlinQualityExtension
import com.bumptech.glide.buildlogic.convention.configureAndroidKotlinQuality
import com.ncorti.ktfmt.gradle.KtfmtExtension
import com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask
import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import dev.detekt.gradle.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

val glideBaseExt = extensions.findByType(GlideBaseExtension::class.java)

val kotlinQualityExt =
  extensions.create("glideKotlinQuality", GlideKotlinQualityExtension::class.java).apply {
    warningsAsErrors.convention(true)
    if (glideBaseExt != null) {
      enableKtfmt.convention(glideBaseExt.enableKtfmt)
    } else {
      enableKtfmt.convention(true)
    }
    enableDetekt.convention(true)
    detektConfigFile.convention(
      isolated.rootProject.projectDirectory.file("config/detekt/detekt.yml")
    )
  }

pluginManager.apply("com.ncorti.ktfmt.gradle")

extensions.configure(KtfmtExtension::class.java) {
  kotlinLangStyle()
}

run {
  val enableKtfmtProp = kotlinQualityExt.enableKtfmt
  tasks.withType<KtfmtBaseTask>().configureEach {
    val enabled = enableKtfmtProp
    onlyIf { enabled.get() }
  }
}

run {
  val warningsAsErrorsProp = kotlinQualityExt.warningsAsErrors
  tasks.withType<KotlinCompilationTask<*>>().configureEach {
    val werror = warningsAsErrorsProp
    compilerOptions {
      allWarningsAsErrors.set(werror)
    }
  }
}

pluginManager.apply("dev.detekt")

run {
  val detektConfigFileProp = kotlinQualityExt.detektConfigFile
  val detektConfigFiles =
    detektConfigFileProp.map { cfg ->
      val f = cfg.asFile
      if (f.isFile) listOf(f) else emptyList()
    }
  val moduleBaseline = layout.projectDirectory.file("detekt-baseline.xml")

  extensions.configure(DetektExtension::class.java) {
    buildUponDefaultConfig.set(true)
    parallel.set(true)
    ignoreFailures.set(false)
    config.setFrom(detektConfigFiles)
    if (moduleBaseline.asFile.isFile) {
      baseline.set(moduleBaseline)
    }
  }

  // Scope default baseline path to plain detektBaseline so variant tasks keep detekt-baseline-<variant>.xml.
  tasks.named("detektBaseline", DetektCreateBaselineTask::class.java).configure {
    baseline.set(moduleBaseline)
  }

  pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
    val kotlinExt = extensions.getByType(KotlinMultiplatformExtension::class.java)
    val buildDir = layout.buildDirectory
    extensions.configure(DetektExtension::class.java) {
      // Defer KMP sourceSet discovery until realization and exclude build/ generated sources.
      source.from(
        providers.provider {
          val buildPath = buildDir.get().asFile.toPath().normalize()
          kotlinExt.sourceSets
            .flatMap { it.kotlin.srcDirs }
            .filter { dir -> !dir.toPath().normalize().startsWith(buildPath) }
            .distinct()
        }
      )
    }
  }

  val enableDetektProp = kotlinQualityExt.enableDetekt
  tasks.withType<Detekt>().configureEach {
    val enabled = enableDetektProp
    onlyIf { enabled.get() }
  }
}

pluginManager.withPlugin("com.android.base") {
  configureAndroidKotlinQuality()
}
