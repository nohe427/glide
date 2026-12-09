package com.bumptech.glide.annotation.ksp

import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.validate
import com.squareup.kotlinpoet.FileSpec

/**
 * Glide's KSP annotation processor.
 *
 * This class recognizes and parses [com.bumptech.glide.module.AppGlideModule]s and
 * [com.bumptech.glide.module.LibraryGlideModule]s that are annotated with
 * [com.bumptech.glide.annotation.GlideModule].
 *
 * `LibraryGlideModule`s are merged into indexes, or classes generated in Glide's package. When a
 * `AppGlideModule` is found, we then generate Glide's configuration so that it calls the
 * `AppGlideModule` and any included `LibraryGlideModules`. Using indexes allows us to process
 * `LibraryGlideModules` in multiple rounds and/or libraries.
 */
class GlideSymbolProcessor(private val environment: SymbolProcessorEnvironment) : SymbolProcessor {
    private var generatedAppGlideModuleName: String? = null
    private val isAppGlideModuleGenerated: Boolean
        get() = generatedAppGlideModuleName != null

    @Suppress("DEPRECATION")
    override fun process(resolver: Resolver): List<KSAnnotated> {
        val symbols = resolver.getSymbolsWithAnnotation("com.bumptech.glide.annotation.GlideModule")
        val (rawValidSymbols, rawInvalidSymbols) = symbols.partition { it.validate() }
        val invalidSymbols = rawInvalidSymbols.sortedDeterministically()
        return try {
            processChecked(resolver, rawValidSymbols, invalidSymbols)
        } catch (e: InvalidGlideSourceException) {
            environment.logger.error(e.userMessage)
            invalidSymbols
        }
    }

    private fun processChecked(
        resolver: Resolver,
        validSymbols: List<KSAnnotated>,
        invalidSymbols: List<KSAnnotated>,
    ): List<KSAnnotated> {
        environment.logger.logging("Found symbols, valid: $validSymbols, invalid: $invalidSymbols")

        val (appGlideModules, libraryGlideModules, nonModuleNodes) =
            ModuleParser.partitionGlideModules(validSymbols)

        if (nonModuleNodes.isNotEmpty()) {
            val invalidModules = nonModuleNodes.map { it.location.toString() }.sorted()

            throw InvalidGlideSourceException(
                GlideSymbolProcessorConstants.INVALID_ANNOTATED_CLASS.format(invalidModules)
            )
        }

        if (appGlideModules.size > 1) {
            throw InvalidGlideSourceException(
                GlideSymbolProcessorConstants.SINGLE_APP_MODULE_ERROR.format(appGlideModules)
            )
        }

        appGlideModules.forEach { appModule ->
            validateGlideModuleClass(
                classDeclaration = appModule,
                moduleKindLabel = "AppGlideModule",
                allowInternal = true,
                allowSamePackageJava = true,
            )
        }

        environment.logger.logging(
            "Found AppGlideModules: $appGlideModules, LibraryGlideModules: $libraryGlideModules"
        )

        return when {
            libraryGlideModules.isNotEmpty() ->
                processLibraryGlideModules(libraryGlideModules, appGlideModules, invalidSymbols)
            appGlideModules.isNotEmpty() ->
                processAppGlideModule(resolver, appGlideModules.single(), invalidSymbols)
            else -> invalidSymbols
        }
    }

    private fun processLibraryGlideModules(
        libraryGlideModules: List<KSClassDeclaration>,
        appGlideModules: List<KSClassDeclaration>,
        invalidSymbols: List<KSAnnotated>,
    ): List<KSAnnotated> {
        if (isAppGlideModuleGenerated) {
            throw InvalidGlideSourceException(
                """Found $libraryGlideModules LibraryGlideModules after processing the AppGlideModule.
            If you generated these LibraryGlideModules via another annotation processing, either
            don't or also generate the AppGlideModule and do so in the same round as the 
            LibraryGlideModules or in a subsequent round"""
            )
        }

        val allowSameModuleInternal = appGlideModules.isNotEmpty()
        return if (allowSameModuleInternal || invalidSymbols.isEmpty()) {
            parseLibraryModulesAndWriteIndex(
                libraryGlideModules,
                allowSameModuleInternal = allowSameModuleInternal,
            )
            invalidSymbols + appGlideModules
        } else {
            val modulesByName =
                LinkedHashMap<LibraryGlideModuleData.LibraryModuleName, LibraryGlideModuleData>(
                    libraryGlideModules.size
                )
            var duplicateNames: MutableSet<String>? = null
            val deferredInternalLibraries = mutableListOf<KSClassDeclaration>()
            for (libraryModule in libraryGlideModules) {
                val qualifiedName =
                    validateLibraryGlideModule(
                        libraryModule = libraryModule,
                        allowInternal = true,
                        allowSamePackageJava = true,
                        deferIfSameModule = true,
                    )
                if (qualifiedName == null) {
                    deferredInternalLibraries.add(libraryModule)
                } else {
                    duplicateNames =
                        recordLibraryModule(
                            modulesByName,
                            duplicateNames,
                            LibraryGlideModuleData(
                                LibraryGlideModuleData.LibraryModuleName(qualifiedName),
                                libraryModule.containingFile,
                            ),
                        )
                }
            }
            if (modulesByName.isNotEmpty()) {
                writeLibraryModulesIndex(
                    finishLibraryModules(environment, modulesByName, duplicateNames)
                )
            }
            invalidSymbols + appGlideModules + deferredInternalLibraries
        }
    }

    private fun processAppGlideModule(
        resolver: Resolver,
        appGlideModule: KSClassDeclaration,
        invalidSymbols: List<KSAnnotated>,
    ): List<KSAnnotated> {
        val previousAppModule = generatedAppGlideModuleName
        if (previousAppModule != null) {
            val conflictingModules = listOf(previousAppModule, appGlideModule.toString()).sorted()
            throw InvalidGlideSourceException(
                GlideSymbolProcessorConstants.SINGLE_APP_MODULE_ERROR.format(conflictingModules)
            )
        }
        return if (invalidSymbols.isNotEmpty()) {
            invalidSymbols + appGlideModule
        } else {
            parseAppGlideModuleAndIndexesAndWriteGeneratedAppGlideModule(resolver, appGlideModule)
            invalidSymbols
        }
    }

    private fun parseAppGlideModuleAndIndexesAndWriteGeneratedAppGlideModule(
        resolver: Resolver,
        appGlideModule: KSClassDeclaration,
    ) {
        val appGlideModuleData =
            AppGlideModuleParser(environment, resolver, appGlideModule).parseAppGlideModule()
        val appGlideModuleGenerator = AppGlideModuleGenerator(appGlideModuleData)
        val appGlideModuleFileSpec: FileSpec = appGlideModuleGenerator.generateAppGlideModule()
        val sources = LinkedHashSet<KSFile>(appGlideModuleData.sources.size + 1)
        for (source in appGlideModuleData.sources) {
            source.containingFile?.let(sources::add)
        }
        appGlideModule.containingFile?.let(sources::add)
        writeFile(appGlideModuleFileSpec, sources, aggregating = true)
        generatedAppGlideModuleName = appGlideModule.toString()
    }

    private fun parseLibraryModulesAndWriteIndex(
        libraryGlideModuleClassDeclarations: List<KSClassDeclaration>,
        allowSameModuleInternal: Boolean,
    ) {
        val libraryGlideModulesParser =
            LibraryGlideModulesParser(
                environment,
                libraryGlideModuleClassDeclarations,
                allowSameModuleInternal = allowSameModuleInternal,
            )
        writeLibraryModulesIndex(libraryGlideModulesParser.parseUnique())
    }

    private fun writeLibraryModulesIndex(uniqueLibraryGlideModules: List<LibraryGlideModuleData>) {
        val moduleNames =
            ArrayList<LibraryGlideModuleData.LibraryModuleName>(uniqueLibraryGlideModules.size)
        val sourceFiles = LinkedHashSet<KSFile>(uniqueLibraryGlideModules.size)
        for (module in uniqueLibraryGlideModules) {
            moduleNames.add(module.name)
            module.containingFile?.let(sourceFiles::add)
        }
        val index: FileSpec = IndexGenerator.generate(moduleNames)
        writeFile(index, sourceFiles, aggregating = true)
    }

    private fun writeFile(file: FileSpec, sources: Collection<KSFile>, aggregating: Boolean) {
        environment.codeGenerator
            .createNewFile(
                Dependencies(aggregating = aggregating, sources = sources.toTypedArray()),
                file.packageName,
                file.name,
            )
            .writer()
            .use { file.writeTo(it) }

        environment.logger.logging("Wrote file: $file")
    }
}

// This class is visible only for testing
// TODO(b/174783094): Add @VisibleForTesting when internal is supported.
object GlideSymbolProcessorConstants {
    // This variable is visible only for testing
    // TODO(b/174783094): Add @VisibleForTesting when internal is supported.
    val PACKAGE_NAME: String = GlideSymbolProcessor::class.java.`package`.name
    val JAVA_ANNOTATION_PACKAGE_NAME: String = "com.bumptech.glide.annotation.compiler"
    const val SINGLE_APP_MODULE_ERROR = "You can have at most one AppGlideModule, but found: %s"
    const val DUPLICATE_LIBRARY_MODULE_ERROR =
        "LibraryGlideModules %s are included more than once, keeping only one!"
    const val INVALID_ANNOTATED_CLASS =
        "@GlideModule annotated classes must implement AppGlideModule or LibraryGlideModule: %s"
}

internal class InvalidGlideSourceException(val userMessage: String) : Exception(userMessage)
