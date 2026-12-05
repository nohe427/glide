import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import org.gradle.api.Action
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.bundling.Jar
import org.gradle.process.ExecOperations

private val JAPICMP_COORDINATE = "com.github.siom79.japicmp:japicmp:0.28.0"
private val METALAVA_COORDINATE = "com.android.tools.metalava:metalava:1.0.0-alpha16"
private val INTERNAL_GLIDE_API_ANNOTATION = "com.bumptech.glide.integration.ktx.InternalGlideApi"

private val JAPICMP_MODULES =
    listOf(
        ":library",
        ":annotation",
        ":integration:avif",
        ":integration:concurrent",
        ":integration:cronet",
        ":integration:gifencoder",
        ":integration:okhttp",
        ":integration:okhttp3",
        ":integration:okhttp4",
        ":integration:recyclerview",
        ":integration:sqljournaldiskcache",
        ":integration:volley",
        ":third_party:disklrucache",
        ":third_party:gif_decoder",
        ":mocks",
        ":integration:compose",
        ":integration:ktx",
    )

private val METALAVA_MODULES =
    listOf(
        ":library",
        ":annotation",
        ":integration:ktx",
        ":integration:compose",
    )

private val BASE_JAPICMP_EXCLUDES =
    listOf("*.R", "*.R\$*", "@$INTERNAL_GLIDE_API_ANNOTATION")

private val MODULE_SCOPED_JAPICMP_EXCLUDES: Map<String, List<String>> =
    mapOf(
        ":library" to
            listOf(
                // Intentionally removed in pre-Phase-0 commit bdfcadf; its Javadoc explicitly
                // marked this experimental flag as removable without deprecation.
                "com.bumptech.glide.GlideBuilder#setBypassResourceDiskCacheForHardwareBitmaps(boolean)",
                "com.bumptech.glide.GlideBuilder\$BypassResourceDiskCacheForHardwareBitmaps",
            ),
        ":integration:compose" to
            listOf(
                // GlidePainter is a Kotlin `internal class` (absent from Metalava public API)
                // whose constructor changed in pre-Phase-0 commit 6abfd41; Kotlin compiles
                // `internal` classes as `public` in JVM bytecode, which japicmp flags without
                // Kotlin metadata awareness.
                "com.bumptech.glide.integration.compose.GlidePainter",
            ),
    )

abstract class JapicmpCheckTask : DefaultTask() {
    @get:Classpath abstract val japicmpClasspath: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val baselineArtifacts: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val currentArtifact: RegularFileProperty

    @get:Classpath abstract val oldClasspath: ConfigurableFileCollection

    @get:Classpath abstract val newClasspath: ConfigurableFileCollection

    @get:Input abstract val accessModifier: Property<String>

    @get:Input abstract val excludes: ListProperty<String>

    @get:Input abstract val ignoreMissingClasses: Property<Boolean>

    @get:Input abstract val modulePath: Property<String>

    @get:Input abstract val baselineCoordinate: Property<String>

    @get:OutputFile abstract val reportFile: RegularFileProperty

    @get:Internal abstract val scratchDir: DirectoryProperty

    @get:Inject abstract val execOperations: ExecOperations

    private fun extractClassesJarIfNeeded(artifact: File, destFile: File): File {
        return when (artifact.extension.lowercase()) {
            "aar" -> {
                destFile.parentFile.mkdirs()
                ZipFile(artifact).use { zip ->
                    val entry =
                        zip.getEntry("classes.jar")
                            ?: throw GradleException(
                                "Expected classes.jar inside AAR ${artifact.absolutePath} for ${modulePath.get()}"
                            )
                    zip.getInputStream(entry).use { input ->
                        destFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                destFile
            }
            "jar" -> artifact
            else ->
                throw GradleException(
                    "Unsupported artifact extension '${artifact.extension}' for ${artifact.absolutePath}"
                )
        }
    }

    private fun prepareClasspathJars(
        files: Set<File>,
        destDir: File,
        archiveToSkip: File,
    ): List<File> {
        val result = mutableListOf<File>()
        var idx = 0
        val skipCanonical = archiveToSkip.canonicalFile
        files.forEach { file ->
            if (!file.exists() || file.canonicalFile == skipCanonical) {
                return@forEach
            }
            when (file.extension.lowercase()) {
                "aar" -> {
                    ZipFile(file).use { zip ->
                        val jarEntries =
                            zip.entries().asSequence().filter { entry ->
                                !entry.isDirectory &&
                                    (entry.name == "classes.jar" ||
                                        entry.name == "api.jar" ||
                                        (entry.name.startsWith("libs/") && entry.name.endsWith(".jar")))
                            }.toList()
                        jarEntries.forEach { entry ->
                            idx++
                            val outJar =
                                File(destDir, "cp-$idx-${file.nameWithoutExtension}-${File(entry.name).name}")
                            outJar.parentFile.mkdirs()
                            zip.getInputStream(entry).use { input ->
                                outJar.outputStream().use { output -> input.copyTo(output) }
                            }
                            result.add(outJar)
                        }
                    }
                }
                "jar" -> result.add(file)
            }
        }
        return result
    }

    @TaskAction
    fun checkCompatibility() {
        val baselineFiles = baselineArtifacts.files
        if (baselineFiles.size != 1) {
            throw GradleException(
                "Expected exactly 1 baseline artifact for ${modulePath.get()} (${baselineCoordinate.get()}), found: $baselineFiles"
            )
        }
        val baselineArtifactFile = baselineFiles.single()
        val currentArtifactFile = currentArtifact.get().asFile
        val workDir = scratchDir.get().asFile
        workDir.deleteRecursively()
        workDir.mkdirs()

        val oldJar = extractClassesJarIfNeeded(baselineArtifactFile, File(workDir, "old-classes.jar"))
        val newJar = extractClassesJarIfNeeded(currentArtifactFile, File(workDir, "new-classes.jar"))

        val oldCpJars = prepareClasspathJars(oldClasspath.files, File(workDir, "old-cp"), baselineArtifactFile)
        val newCpJars = prepareClasspathJars(newClasspath.files, File(workDir, "new-cp"), currentArtifactFile)

        val cliArgs = mutableListOf(
            "-o",
            oldJar.absolutePath,
            "-n",
            newJar.absolutePath,
            "-a",
            accessModifier.get(),
            "-b",
            "--error-on-binary-incompatibility",
        )
        val excludeList = excludes.get()
        if (excludeList.isNotEmpty()) {
            cliArgs.add("-e")
            cliArgs.add(excludeList.joinToString(";"))
        }
        if (oldCpJars.isNotEmpty() || newCpJars.isNotEmpty()) {
            val effectiveOldCp = oldCpJars.ifEmpty { listOf(oldJar) }
            val effectiveNewCp = newCpJars.ifEmpty { listOf(newJar) }
            cliArgs.add("--old-classpath")
            cliArgs.add(effectiveOldCp.joinToString(File.pathSeparator) { it.absolutePath })
            cliArgs.add("--new-classpath")
            cliArgs.add(effectiveNewCp.joinToString(File.pathSeparator) { it.absolutePath })
        }
        if (ignoreMissingClasses.get()) {
            cliArgs.add("--ignore-missing-classes")
        }

        val outputBuffer = ByteArrayOutputStream()
        val result =
            execOperations.javaexec {
                classpath = japicmpClasspath
                mainClass.set("japicmp.JApiCmp")
                args(cliArgs)
                standardOutput = outputBuffer
                errorOutput = outputBuffer
                isIgnoreExitValue = true
            }

        val outputText = outputBuffer.toString(Charsets.UTF_8.name())
        val outReport = reportFile.get().asFile
        outReport.parentFile.mkdirs()
        outReport.writeText(
            "Module: ${modulePath.get()}\n" +
                "Baseline: ${baselineCoordinate.get()} (${baselineArtifactFile.name})\n" +
                "Current: ${currentArtifactFile.name}\n" +
                "ExitCode: ${result.exitValue}\n\n" +
                outputText,
            Charsets.UTF_8,
        )

        if (result.exitValue != 0) {
            throw GradleException(
                "japicmp binary compatibility check failed for ${modulePath.get()} against ${baselineCoordinate.get()}:\n$outputText"
            )
        }
        logger.lifecycle(
            "japicmpCheck PASSED for ${modulePath.get()} against ${baselineCoordinate.get()}"
        )
    }
}

abstract class MetalavaApiBaseTask : DefaultTask() {
    @get:Classpath abstract val metalavaClasspath: ConfigurableFileCollection

    @get:InputFiles
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirs: ConfigurableFileCollection

    @get:Classpath abstract val compileClasspath: ConfigurableFileCollection

    @get:Classpath abstract val bootClasspath: ConfigurableFileCollection

    @get:Input @get:Optional abstract val jdkHome: Property<String>

    @get:Input abstract val javaSourceLevel: Property<String>

    @get:Input @get:Optional abstract val kotlinSourceLevel: Property<String>

    @get:Input abstract val hideAnnotations: ListProperty<String>

    @get:Input abstract val signatureFormat: Property<String>

    @get:Input abstract val modulePath: Property<String>

    @get:Inject abstract val execOperations: ExecOperations

    protected fun runMetalava(outputSignatureFile: File) {
        val existingSourceDirs = sourceDirs.files.filter { it.exists() && it.isDirectory }
        if (existingSourceDirs.isEmpty()) {
            throw GradleException("No source directories found for Metalava on ${modulePath.get()}")
        }
        outputSignatureFile.parentFile.mkdirs()

        val fullClasspath =
            (bootClasspath.files + compileClasspath.files).filter { it.exists() }.distinct()

        val cliArgs = mutableListOf(
            "--source-path",
            existingSourceDirs.joinToString(File.pathSeparator) { it.absolutePath },
            "--api",
            outputSignatureFile.absolutePath,
            "--format=${signatureFormat.get()}",
            "--java-source",
            javaSourceLevel.get(),
            "--hide",
            "ReferencesHidden",
            "--hide",
            "DeprecationMismatch",
        )
        val ktLevel = kotlinSourceLevel.orNull
        if (!ktLevel.isNullOrBlank()) {
            cliArgs.add("--kotlin-source")
            cliArgs.add(ktLevel)
        }
        val jdk = jdkHome.orNull
        if (!jdk.isNullOrBlank()) {
            cliArgs.add("--jdk-home")
            cliArgs.add(jdk)
        }
        if (fullClasspath.isNotEmpty()) {
            cliArgs.add("--classpath")
            cliArgs.add(fullClasspath.joinToString(File.pathSeparator) { it.absolutePath })
        }
        hideAnnotations.get().forEach { annotation ->
            cliArgs.add("--hide-annotation")
            cliArgs.add(annotation)
        }

        val outputBuffer = ByteArrayOutputStream()
        val result =
            execOperations.javaexec {
                classpath = metalavaClasspath
                mainClass.set("com.android.tools.metalava.Driver")
                args(cliArgs)
                standardOutput = outputBuffer
                errorOutput = outputBuffer
                isIgnoreExitValue = true
            }

        val outputText = outputBuffer.toString(Charsets.UTF_8.name())
        if (result.exitValue != 0 || !outputSignatureFile.isFile) {
            throw GradleException(
                "Metalava failed for ${modulePath.get()} (exit=${result.exitValue}):\n$outputText"
            )
        }
        if (outputText.isNotBlank()) {
            logger.info("Metalava output for ${modulePath.get()}:\n$outputText")
        }
    }
}

abstract class UpdateMetalavaApiTask : MetalavaApiBaseTask() {
    @get:OutputFile abstract val apiFile: RegularFileProperty

    @TaskAction
    fun update() {
        val outFile = apiFile.get().asFile
        runMetalava(outFile)
        logger.lifecycle("Updated API signature file: ${outFile.absolutePath}")
    }
}

abstract class CheckMetalavaApiTask : MetalavaApiBaseTask() {
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val expectedApiFile: RegularFileProperty

    @get:OutputFile abstract val generatedApiFile: RegularFileProperty

    @TaskAction
    fun check() {
        val expectedFile = expectedApiFile.get().asFile
        if (!expectedFile.isFile || expectedFile.length() == 0L) {
            throw GradleException(
                "Missing or empty API signature file ${expectedFile.absolutePath} for ${modulePath.get()}. " +
                    "Run ./gradlew updateApi to generate it."
            )
        }
        val actualFile = generatedApiFile.get().asFile
        runMetalava(actualFile)

        val expectedLines = expectedFile.readText(Charsets.UTF_8).replace("\r\n", "\n").lines()
        val actualLines = actualFile.readText(Charsets.UTF_8).replace("\r\n", "\n").lines()
        if (expectedLines != actualLines) {
            val diffSummary = buildLineDiff(expectedLines, actualLines)
            throw GradleException(
                "API signature mismatch for ${modulePath.get()} against ${expectedFile.absolutePath}.\n" +
                    "If this API change is intentional, run `./gradlew updateApi`.\n\n$diffSummary"
            )
        }
        logger.lifecycle("checkApi PASSED for ${modulePath.get()}")
    }

    private fun buildLineDiff(expected: List<String>, actual: List<String>): String {
        val expectedSet = expected.toSet()
        val actualSet = actual.toSet()
        val removed = expected.filter { it !in actualSet }
        val added = actual.filter { it !in expectedSet }
        val sb = StringBuilder()
        if (removed.isNotEmpty()) {
            sb.appendLine("Removed / changed lines (present in api/current.txt, missing in current API):")
            removed.take(50).forEach { sb.appendLine("  - $it") }
            if (removed.size > 50) sb.appendLine("  ... (${removed.size - 50} more)")
        }
        if (added.isNotEmpty()) {
            sb.appendLine("Added / changed lines (present in current API, missing in api/current.txt):")
            added.take(50).forEach { sb.appendLine("  + $it") }
            if (added.size > 50) sb.appendLine("  ... (${added.size - 50} more)")
        }
        if (removed.isEmpty() && added.isEmpty()) {
            sb.appendLine("Lines differ in ordering or whitespace.")
        }
        return sb.toString()
    }
}

data class AndroidReleaseVariantHandle(
    val aarFile: Provider<RegularFile>,
    val bootClasspath: Provider<List<RegularFile>>,
    val compileClasspath: FileCollection,
    val javaStaticSources: Provider<out Collection<Directory>>?,
    val kotlinStaticSources: Provider<out Collection<Directory>>?,
)

@Suppress("UNCHECKED_CAST")
fun onAndroidReleaseVariant(
    targetProject: Project,
    configure: (AndroidReleaseVariantHandle) -> Unit,
) {
    val androidComponents = targetProject.extensions.getByName("androidComponents")
    val agpClassLoader = androidComponents.javaClass.classLoader
    val sdkComponents = androidComponents.javaClass.getMethod("getSdkComponents").invoke(androidComponents)
    val bootClasspathProvider =
        sdkComponents.javaClass.getMethod("getBootClasspath").invoke(sdkComponents)
            as Provider<List<RegularFile>>
    val selector = androidComponents.javaClass.getMethod("selector").invoke(androidComponents)
    val releaseSelector =
        selector.javaClass.getMethod("withBuildType", String::class.java).invoke(selector, "release")
    val onVariantsMethod =
        androidComponents.javaClass.methods.first { m ->
            m.name == "onVariants" &&
                m.parameterCount == 2 &&
                m.parameterTypes[1] == Action::class.java
        }

    val variantAction =
        object : Action<Any> {
            override fun execute(variant: Any) {
                val artifacts = variant.javaClass.getMethod("getArtifacts").invoke(variant)
                val singleArtifactAarClass =
                    agpClassLoader.loadClass("com.android.build.api.artifact.SingleArtifact\$AAR")
                val singleArtifactClass =
                    agpClassLoader.loadClass("com.android.build.api.artifact.SingleArtifact")
                val aarInstance = singleArtifactAarClass.getField("INSTANCE").get(null)
                val aarFileProvider =
                    artifacts.javaClass.getMethod("get", singleArtifactClass).invoke(artifacts, aarInstance)
                        as Provider<RegularFile>
                val compileClasspath =
                    variant.javaClass.getMethod("getCompileClasspath").invoke(variant) as FileCollection
                val sources = variant.javaClass.getMethod("getSources").invoke(variant)
                val javaSourcesObj = sources.javaClass.getMethod("getJava").invoke(sources)
                val kotlinSourcesObj = sources.javaClass.getMethod("getKotlin").invoke(sources)
                val javaStatic =
                    javaSourcesObj?.let {
                        it.javaClass.getMethod("getStatic").invoke(it) as Provider<out Collection<Directory>>
                    }
                val kotlinStatic =
                    kotlinSourcesObj?.let {
                        it.javaClass.getMethod("getStatic").invoke(it) as Provider<out Collection<Directory>>
                    }
                configure(
                    AndroidReleaseVariantHandle(
                        aarFile = aarFileProvider,
                        bootClasspath = bootClasspathProvider,
                        compileClasspath = compileClasspath,
                        javaStaticSources = javaStatic,
                        kotlinStaticSources = kotlinStatic,
                    )
                )
            }
        }
    onVariantsMethod.invoke(androidComponents, releaseSelector, variantAction)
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

dependencies {
    add(abiJapicmpTool.name, JAPICMP_COORDINATE)
    add(abiMetalavaTool.name, METALAVA_COORDINATE)
}

val rootJapicmpCheck =
    tasks.register("japicmpCheck") {
        group = "verification"
        description =
            "Runs japicmp binary ABI compatibility checks for all 17 published runtime/API modules."
    }

val rootCheckApi =
    tasks.register("checkApi") {
        group = "verification"
        description = "Checks Metalava API signature files against api/current.txt."
    }

val rootUpdateApi =
    tasks.register("updateApi") {
        group = "verification"
        description = "Updates checked-in Metalava api/current.txt signature files."
    }

fun Project.requiredStringProperty(key: String): String =
    findProperty(key)?.toString()?.takeIf { it.isNotBlank() }
        ?: throw GradleException("Missing required property '$key' for project $path")

JAPICMP_MODULES.forEach { modulePath ->
    val targetProject = project(modulePath)
    val groupId = targetProject.requiredStringProperty("GROUP")
    val artifactId = targetProject.requiredStringProperty("POM_ARTIFACT_ID")
    val baselineVersion = targetProject.requiredStringProperty("VERSION_NAME")
    val baselineCoord = "$groupId:$artifactId:$baselineVersion"

    val baselineDep = targetProject.dependencies.create(baselineCoord)
    val baselineArchiveConfig =
        targetProject.configurations.detachedConfiguration(baselineDep).apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = false
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, targetProject.objects.named(Usage.JAVA_API))
                attribute(Category.CATEGORY_ATTRIBUTE, targetProject.objects.named(Category.LIBRARY))
            }
        }

    val baselineClasspathConfig =
        targetProject.configurations.detachedConfiguration(baselineDep).apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = true
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, targetProject.objects.named(Usage.JAVA_RUNTIME))
                attribute(Category.CATEGORY_ATTRIBUTE, targetProject.objects.named(Category.LIBRARY))
            }
        }

    fun registerJapicmpForModule(configureArtifactAndClasspath: JapicmpCheckTask.() -> Unit) {
        val taskProvider =
            targetProject.tasks.register("japicmpCheck", JapicmpCheckTask::class.java) {
                group = "verification"
                description = "Checks binary ABI compatibility of $modulePath against $baselineCoord"
                japicmpClasspath.from(abiJapicmpTool)
                baselineArtifacts.from(baselineArchiveConfig)
                oldClasspath.from(baselineClasspathConfig)
                accessModifier.set("protected")
                excludes.set(
                    BASE_JAPICMP_EXCLUDES +
                        MODULE_SCOPED_JAPICMP_EXCLUDES[modulePath].orEmpty()
                )
                ignoreMissingClasses.set(true)
                this.modulePath.set(modulePath)
                baselineCoordinate.set(baselineCoord)
                reportFile.set(targetProject.layout.buildDirectory.file("reports/abi-compat/japicmp.txt"))
                scratchDir.set(targetProject.layout.buildDirectory.dir("tmp/japicmp"))
                configureArtifactAndClasspath()
            }
        rootJapicmpCheck.configure { dependsOn(taskProvider) }
    }

    targetProject.pluginManager.withPlugin("com.android.library") {
        onAndroidReleaseVariant(targetProject) { variant ->
            registerJapicmpForModule {
                currentArtifact.set(variant.aarFile)
                oldClasspath.from(variant.bootClasspath)
                newClasspath.from(variant.bootClasspath)
                newClasspath.from(variant.compileClasspath)
            }
        }
    }

    targetProject.pluginManager.withPlugin("java") {
        targetProject.afterEvaluate {
            if (!targetProject.pluginManager.hasPlugin("com.android.library") &&
                targetProject.tasks.findByName("japicmpCheck") == null
            ) {
                registerJapicmpForModule {
                    val jarTask = targetProject.tasks.named("jar", Jar::class.java)
                    currentArtifact.set(jarTask.flatMap { it.archiveFile })
                    val javaExt = targetProject.extensions.getByType(JavaPluginExtension::class.java)
                    newClasspath.from(javaExt.sourceSets.getByName("main").compileClasspath)
                }
            }
        }
    }
}

METALAVA_MODULES.forEach { modulePath ->
    val targetProject = project(modulePath)
    val signatureFile = targetProject.layout.projectDirectory.file("api/current.txt")

    fun registerMetalavaTasks(configureModuleInputs: MetalavaApiBaseTask.() -> Unit) {
        val updateTask =
            targetProject.tasks.register("updateApi", UpdateMetalavaApiTask::class.java) {
                group = "verification"
                description = "Generates api/current.txt for $modulePath using Metalava"
                metalavaClasspath.from(abiMetalavaTool)
                hideAnnotations.set(listOf(INTERNAL_GLIDE_API_ANNOTATION))
                signatureFormat.set("4.0")
                this.modulePath.set(modulePath)
                apiFile.set(signatureFile)
                configureModuleInputs()
            }

        val checkTask =
            targetProject.tasks.register("checkApi", CheckMetalavaApiTask::class.java) {
                group = "verification"
                description = "Verifies $modulePath against api/current.txt using Metalava"
                metalavaClasspath.from(abiMetalavaTool)
                hideAnnotations.set(listOf(INTERNAL_GLIDE_API_ANNOTATION))
                signatureFormat.set("4.0")
                this.modulePath.set(modulePath)
                expectedApiFile.set(signatureFile)
                generatedApiFile.set(
                    targetProject.layout.buildDirectory.file("reports/abi-compat/metalava-current.txt")
                )
                mustRunAfter(updateTask)
                configureModuleInputs()
            }

        rootUpdateApi.configure { dependsOn(updateTask) }
        rootCheckApi.configure { dependsOn(checkTask) }
    }

    targetProject.pluginManager.withPlugin("com.android.library") {
        onAndroidReleaseVariant(targetProject) { variant ->
            val javaVersionStr =
                if (modulePath == ":integration:compose") "11" else "1.8"
            val kotlinVersionStr =
                if (modulePath == ":integration:ktx" || modulePath == ":integration:compose") "1.9" else null
            registerMetalavaTasks {
                variant.javaStaticSources?.let { sourceDirs.from(it) }
                variant.kotlinStaticSources?.let { sourceDirs.from(it) }
                compileClasspath.from(variant.compileClasspath)
                bootClasspath.from(variant.bootClasspath)
                javaSourceLevel.set(javaVersionStr)
                if (kotlinVersionStr != null) {
                    kotlinSourceLevel.set(kotlinVersionStr)
                }
            }
        }
    }

    targetProject.pluginManager.withPlugin("java") {
        targetProject.afterEvaluate {
            if (!targetProject.pluginManager.hasPlugin("com.android.library") &&
                targetProject.tasks.findByName("checkApi") == null
            ) {
                registerMetalavaTasks {
                    val javaExt = targetProject.extensions.getByType(JavaPluginExtension::class.java)
                    val mainSourceSet = javaExt.sourceSets.getByName("main")
                    sourceDirs.from(mainSourceSet.java.srcDirs)
                    compileClasspath.from(mainSourceSet.compileClasspath)
                    jdkHome.set(targetProject.providers.systemProperty("java.home"))
                    javaSourceLevel.set(javaExt.sourceCompatibility.toString())
                }
            }
        }
    }
}
