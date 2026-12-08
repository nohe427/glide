package com.bumptech.glide.buildlogic.convention

import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

abstract class GlideJavaQualityExtension {
  abstract val enableErrorProne: Property<Boolean>
  abstract val errorProneDisabledChecks: ListProperty<String>
  abstract val enablePmd: Property<Boolean>
  abstract val pmdRuleSetFile: RegularFileProperty
}

abstract class GlideKotlinQualityExtension {
  abstract val warningsAsErrors: Property<Boolean>
  abstract val enableKtfmt: Property<Boolean>
  abstract val enableDetekt: Property<Boolean>
  abstract val detektConfigFile: RegularFileProperty
}

abstract class GlideApiCompatExtension {
  abstract val enableJapicmp: Property<Boolean>
  abstract val enableMetalava: Property<Boolean>
  abstract val baselineVersion: Property<String>
  abstract val japicmpExcludes: ListProperty<String>
  abstract val metalavaJavaSourceLevel: Property<String>
  abstract val metalavaKotlinSourceLevel: Property<String>
  abstract val hideAnnotations: ListProperty<String>
  abstract val signatureFile: RegularFileProperty
}
