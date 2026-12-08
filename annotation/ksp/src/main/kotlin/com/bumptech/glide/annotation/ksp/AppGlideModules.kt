package com.bumptech.glide.annotation.ksp

import com.bumptech.glide.annotation.Excludes
import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.TypeSpec
import kotlin.reflect.KClass

// This class is visible only for testing
// TODO(b/174783094): Add @VisibleForTesting when internal is supported.
object AppGlideModuleConstants {
    // This variable is visible only for testing
    // TODO(b/174783094): Add @VisibleForTesting when internal is supported.
    const val INVALID_MODULE_MESSAGE =
        "Your AppGlideModule must have at least one constructor that has either no parameters or " +
            "accepts only a Context."
    // This variable is visible only for testing
    // TODO(b/174783094): Add @VisibleForTesting when internal is supported.
    const val INVALID_EXCLUDES_ANNOTATION_MESSAGE =
        """
     @Excludes on %s is invalid. The value argument of your @Excludes annotation must be set to 
     either a single LibraryGlideModule class or a non-empty list of LibraryGlideModule classes. 
     Remove the annotation if you do not wish to exclude any LibraryGlideModules. Include each 
     LibraryGlideModule you do wish to exclude exactly once. Do not put types other than 
     LibraryGlideModules in the argument list"""

    private const val CONTEXT_NAME = "Context"
    private const val CONTEXT_PACKAGE = "android.content"
    internal const val GLIDE_PACKAGE_NAME = "com.bumptech.glide"
    internal const val CONTEXT_QUALIFIED_NAME = "$CONTEXT_PACKAGE.$CONTEXT_NAME"
    internal const val GENERATED_ROOT_MODULE_PACKAGE_NAME = GLIDE_PACKAGE_NAME
    internal const val INDEX_EXTENSIONS_NAME = "extensions"
    internal const val JAVA_INDEX_QUALIFIED_NAME = "com.bumptech.glide.annotation.compiler.Index"

    internal val CONTEXT_CLASS_NAME = ClassName(CONTEXT_PACKAGE, CONTEXT_NAME)
}

internal data class AppGlideModuleData(
    val name: ClassName,
    val constructor: Constructor,
    val allowedLibraryGlideModuleNames: List<String>,
    val sources: List<KSDeclaration>,
) {
    internal data class Constructor(val hasContext: Boolean)
}

/**
 * Given a [com.bumptech.glide.module.AppGlideModule] class declaration provided by the developer,
 * validate the class and produce a fully parsed [AppGlideModuleData] that allows us to generate a
 * valid [com.bumptech.glide.GeneratedAppGlideModule] implementation without further introspection.
 */
internal class AppGlideModuleParser(
    private val environment: SymbolProcessorEnvironment,
    private val resolver: Resolver,
    private val appGlideModuleClass: KSClassDeclaration,
) {

    fun parseAppGlideModule(): AppGlideModuleData {
        validateGlideModuleClass(
            classDeclaration = appGlideModuleClass,
            moduleKindLabel = "AppGlideModule",
            allowInternal = true,
            allowSamePackageJava = true,
        )
        val constructor = parseAppGlideModuleConstructorOrThrow()
        val qualifiedName =
            appGlideModuleClass.qualifiedName?.asString()
                ?: throw InvalidGlideSourceException(
                    "AppGlideModule ${appGlideModuleClass.simpleName.asString()} at " +
                        "${appGlideModuleClass.location} must have a qualified name."
                )
        val name = ClassName.bestGuess(qualifiedName)

        val (indexFiles, allLibraryModuleNames) = getIndexesAndLibraryGlideModuleNames()
        val excludedGlideModuleClassNames = getExcludedGlideModuleClassNames()
        val filteredGlideModuleClassNames =
            allLibraryModuleNames.filterNot { excludedGlideModuleClassNames.contains(it) }
        validateResolvedLibraryModules(filteredGlideModuleClassNames)

        return AppGlideModuleData(
            name = name,
            constructor = constructor,
            allowedLibraryGlideModuleNames = filteredGlideModuleClassNames,
            sources = indexFiles,
        )
    }

    private fun validateResolvedLibraryModules(libraryModuleNames: List<String>) {
        for (moduleName in libraryModuleNames) {
            val resolvedClass =
                resolver.getClassDeclarationByName(resolver.getKSNameFromString(moduleName))
                    ?: continue
            val isSameModule = resolvedClass.isInSameModule()
            validateLibraryGlideModule(
                libraryModule = resolvedClass,
                allowInternal = isSameModule,
                allowSamePackageJava = isSameModule,
            )
        }
    }

    private fun getExcludedGlideModuleClassNames(): Set<String> {
        val excludesAnnotation =
            appGlideModuleClass.atMostOneExcludesAnnotation() ?: return emptySet()
        environment.logger.logging(
            "Found excludes annotation arguments: ${excludesAnnotation.arguments}"
        )
        return parseExcludesAnnotationArgumentsOrNull(excludesAnnotation)
            ?: throw InvalidGlideSourceException(
                AppGlideModuleConstants.INVALID_EXCLUDES_ANNOTATION_MESSAGE.format(
                    appGlideModuleClass.qualifiedName?.asString()
                )
            )
    }

    /**
     * Given a list of arguments from an [com.bumptech.glide.annotation.Excludes] annotation, parses
     * and returns a list of qualified names of the excluded
     * [com.bumptech.glide.module.LibraryGlideModule] implementations, or returns null if the
     * arguments are invalid.
     *
     * Ideally we'd throw more specific exceptions based on the type of failure. However, there are
     * a bunch of individual failure types and they differ depending on whether the source was
     * written in Java or Kotlin. Rather than trying to describe every failure in detail, we'll just
     * return null and allow callers to describe the correct behavior.
     */
    private fun parseExcludesAnnotationArgumentsOrNull(
        excludesAnnotation: KSAnnotation
    ): Set<String>? {
        val valueArguments: List<KSType> = excludesAnnotation.valueArgumentList() ?: return null
        if (valueArguments.isEmpty()) {
            return null
        }
        val uniqueLibraryGlideModuleNames = HashSet<String>(valueArguments.size)
        for (typeArgument in valueArguments) {
            val declaration =
                typeArgument.declaration.unwrapTypeAlias() as? KSClassDeclaration ?: return null
            if (ModuleParser.classifyModuleKind(declaration) != ModuleParser.ModuleKind.LIBRARY) {
                return null
            }
            val qualifiedName = declaration.qualifiedName?.asString() ?: return null
            if (!uniqueLibraryGlideModuleNames.add(qualifiedName)) {
                return null
            }
        }
        return uniqueLibraryGlideModuleNames
    }

    /**
     * Parses the `value` argument as a list of the given type, or returns `null` if the annotation
     * has multiple arguments or `value` has any entries that are not of the expected type `T`.
     *
     * `value` is the name of the default annotation parameter allowed by syntax like
     * `@Excludes(argument)` or `@Excludes(argument1, argument2)` or `@Excludes({argument1,
     * argument2})`, depending on the source type (Kotlin or Java). This method requires that the
     * annotation has exactly one `value` argument of a given type and standardizes the differences
     * KSP produces between Kotlin and Java source.
     *
     * To make this function more general purpose, we should assert that the values are of type T
     * rather just returning null. For our current single use case, returning null matches the use
     * case for the caller better than throwing.
     */
    private inline fun <reified T> KSAnnotation.valueArgumentList(): List<T>? {
        // Require that the annotation has a single value argument that points either to a single
        // thing or a list of things (A or [A, B, C]). Search explicit arguments first (requiring at
        // most one argument named "value") and fall back to defaultArguments when arguments is
        // empty.
        // e.g. @Excludes(value = (A or [A, B, C])) -> (A or [A, B, C])
        val valueArgument =
            when (arguments.size) {
                0 -> defaultArguments.singleOrNull { it.name?.asString() == "value" }
                1 -> arguments.single().takeIf { it.name?.asString() == "value" }
                else -> null
            }
        val valueParameterValue: Any? = valueArgument?.value

        // Next unify the types by verifying that it either has a single value of T, or a List of
        // T and converting both to List<T>
        // (A or [A, B, C]) -> ([A] or [A, B, C]) with the correct types
        return when (valueParameterValue) {
            is List<*> -> valueParameterValue.asListGivenTypeOfOrNull()
            is T -> listOf(valueParameterValue)
            else -> null
        }
    }

    private inline fun <reified T> List<*>.asListGivenTypeOfOrNull(): List<T>? =
        filterIsInstance(T::class.java).takeIf { it.size == size }

    private fun parseAppGlideModuleConstructorOrThrow(): AppGlideModuleData.Constructor {
        var hasAccessibleEmptyConstructor = false
        var hasAccessibleContextConstructor = false
        var hasMatchingParameterConstructor = false
        for (constructor in appGlideModuleClass.getConstructors()) {
            val matchesEmpty = constructor.parameters.isEmpty()
            val matchesContext = !matchesEmpty && constructor.hasSingleContextParameter()
            if (matchesEmpty || matchesContext) {
                hasMatchingParameterConstructor = true
                if (
                    constructor.isAccessibleFromGeneratedModule(
                        owner = appGlideModuleClass,
                        allowInternal = true,
                        allowSamePackageJava = true,
                    )
                ) {
                    if (matchesContext) {
                        hasAccessibleContextConstructor = true
                        break
                    }
                    hasAccessibleEmptyConstructor = true
                }
            }
        }
        if (!hasAccessibleEmptyConstructor && !hasAccessibleContextConstructor) {
            val message =
                if (hasMatchingParameterConstructor) {
                    "AppGlideModule ${appGlideModuleClass.qualifiedName?.asString()} at " +
                        "${appGlideModuleClass.location} must have an accessible zero-argument " +
                        "or Context constructor."
                } else {
                    AppGlideModuleConstants.INVALID_MODULE_MESSAGE
                }
            throw InvalidGlideSourceException(message)
        }
        return AppGlideModuleData.Constructor(hasAccessibleContextConstructor)
    }

    private fun KSFunctionDeclaration.hasSingleContextParameter(): Boolean {
        if (parameters.size != 1) {
            return false
        }
        val resolvedDeclaration = parameters.single().type.resolve().declaration.unwrapTypeAlias()
        return AppGlideModuleConstants.CONTEXT_QUALIFIED_NAME ==
            resolvedDeclaration.qualifiedName?.asString()
    }

    private data class IndexFilesAndLibraryModuleNames(
        val indexFiles: List<KSDeclaration>,
        val libraryModuleNames: List<String>,
    )

    @OptIn(KspExperimental::class)
    private fun getIndexesAndLibraryGlideModuleNames(): IndexFilesAndLibraryModuleNames {
        val allIndexFiles: MutableList<KSDeclaration> = mutableListOf()
        val allLibraryGlideModuleNames = sortedSetOf<String>()

        val allIndexesAndLibraryModules =
            getAllLibraryNamesFromJavaIndexes() + getAllLibraryNamesFromKspIndexes()
        for ((index, libraryGlideModuleNames) in allIndexesAndLibraryModules) {
            allIndexFiles.add(index)
            allLibraryGlideModuleNames.addAll(libraryGlideModuleNames)
        }

        // Deduplicate and sort globally by ASCII/UTF-16 lexicographical order (String.compareTo)
        // for exact deterministic parity with APT's AppModuleGenerator.java (Collections.sort),
        // regardless of whether each library dependency was compiled with APT or KSP.
        // In ASCII order, uppercase letters (e.g., default-package "LibraryModule", 'L') precede
        // lowercase package prefixes (e.g.,
        // "com.bumptech.glide.integration.okhttp3.OkHttpLibraryGlideModule", 'c').
        return IndexFilesAndLibraryModuleNames(
            indexFiles =
                allIndexFiles.sortedDeterministically().distinctBy {
                    it.qualifiedName?.asString() ?: it
                },
            libraryModuleNames = allLibraryGlideModuleNames.toList(),
        )
    }

    internal data class IndexAndLibraryModuleNames(
        val index: KSDeclaration,
        val libraryModuleNames: List<String>,
    )

    private fun getAllLibraryNamesFromKspIndexes(): List<IndexAndLibraryModuleNames> =
        getAllLibraryNamesFromIndexes(GlideSymbolProcessorConstants.PACKAGE_NAME) { index ->
            extractGlideModulesFromKspIndexAnnotation(index)
        }

    private fun getAllLibraryNamesFromJavaIndexes(): List<IndexAndLibraryModuleNames> =
        getAllLibraryNamesFromIndexes(GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME) {
            index ->
            extractGlideModulesFromJavaIndexAnnotation(index)
        }

    @OptIn(KspExperimental::class)
    private fun getAllLibraryNamesFromIndexes(
        packageName: String,
        extractLibraryModuleNamesFromIndex: (KSDeclaration) -> List<String>,
    ) = buildList {
        val declarations =
            resolver.getDeclarationsFromPackage(packageName).toList().sortedDeterministically()
        declarations.forEach { index: KSDeclaration ->
            val libraryGlideModuleNames = extractLibraryModuleNamesFromIndex(index)
            if (libraryGlideModuleNames.isNotEmpty()) {
                environment.logger.info(
                    "Found index annotation: $index with modules: $libraryGlideModuleNames"
                )
                add(IndexAndLibraryModuleNames(index, libraryGlideModuleNames))
            }
        }
    }

    private fun extractGlideModulesFromJavaIndexAnnotation(index: KSDeclaration): List<String> {
        val indexAnnotation: KSAnnotation =
            index.atMostOneJavaIndexAnnotation() ?: return emptyList()
        return indexAnnotation.getModuleArgumentValues(isJavaCompilerIndex = true)
    }

    private fun extractGlideModulesFromKspIndexAnnotation(index: KSDeclaration): List<String> {
        val indexAnnotation: KSAnnotation =
            index.atMostOneKspIndexAnnotation() ?: return emptyList()
        return indexAnnotation.getModuleArgumentValues(isJavaCompilerIndex = false)
    }

    private fun KSAnnotation.getModuleArgumentValues(isJavaCompilerIndex: Boolean): List<String> {
        val modulesArgument =
            arguments.find { it.name?.getShortName() == IndexGenerator.INDEX_MODULES_NAME }
                ?: defaultArguments.find {
                    it.name?.getShortName() == IndexGenerator.INDEX_MODULES_NAME
                }

        if (modulesArgument == null) {
            val hasExtensionsArgument =
                arguments.any {
                    it.name?.getShortName() == AppGlideModuleConstants.INDEX_EXTENSIONS_NAME
                }
            if (isJavaCompilerIndex && hasExtensionsArgument) {
                return emptyList()
            }
            throw InvalidGlideSourceException("Found an invalid internal Glide index: $this")
        }

        return when (val result = modulesArgument.value) {
            is String -> listOf(result)
            is List<*> -> {
                if (result.all { it is String }) {
                    @Suppress("UNCHECKED_CAST")
                    result as List<String>
                } else {
                    throw InvalidGlideSourceException(
                        "Found an invalid internal Glide index: $this"
                    )
                }
            }
            else ->
                throw InvalidGlideSourceException("Found an invalid internal Glide index: $this")
        }
    }

    private fun KSDeclaration.atMostOneJavaIndexAnnotation() =
        atMostOneAnnotation(AppGlideModuleConstants.JAVA_INDEX_QUALIFIED_NAME)

    private fun KSDeclaration.atMostOneKspIndexAnnotation() = atMostOneAnnotation(Index::class)

    private fun KSDeclaration.atMostOneExcludesAnnotation() = atMostOneAnnotation(Excludes::class)

    private fun KSDeclaration.atMostOneAnnotation(
        annotation: KClass<out Annotation>
    ): KSAnnotation? = atMostOneAnnotation(annotation.qualifiedName)

    private fun KSDeclaration.atMostOneAnnotation(annotationQualifiedName: String?): KSAnnotation? {
        if (annotationQualifiedName == null) {
            return null
        }
        val matchingAnnotations: List<KSAnnotation> =
            annotations
                .filter {
                    val annotationDeclaration =
                        it.annotationType.resolve().declaration.unwrapTypeAlias()
                    annotationQualifiedName == annotationDeclaration.qualifiedName?.asString()
                }
                .toList()
        if (matchingAnnotations.size > 1) {
            throw InvalidGlideSourceException(
                """Expected 0 or 1 $annotationQualifiedName annotations on $qualifiedName, but found: 
          ${matchingAnnotations.size}"""
            )
        }
        return matchingAnnotations.singleOrNull()
    }
}

/**
 * Given valid [AppGlideModuleData], writes a Kotlin implementation of
 * [com.bumptech.glide.GeneratedAppGlideModule].
 *
 * This class should obtain all of its data from [AppGlideModuleData] and should not interact with
 * any ksp classes. In the long run, the restriction may allow us to share code between the Java and
 * Kotlin processors.
 */
internal class AppGlideModuleGenerator(private val appGlideModuleData: AppGlideModuleData) {

    fun generateAppGlideModule(): FileSpec {
        val generatedAppGlideModuleClass = generateAppGlideModuleClass(appGlideModuleData)
        return FileSpec.builder(
                AppGlideModuleConstants.GLIDE_PACKAGE_NAME,
                "GeneratedAppGlideModuleImpl",
            )
            .addType(generatedAppGlideModuleClass)
            .build()
    }

    private fun generateAppGlideModuleClass(data: AppGlideModuleData): TypeSpec {
        return TypeSpec.classBuilder("GeneratedAppGlideModuleImpl")
            .superclass(
                ClassName(
                    AppGlideModuleConstants.GENERATED_ROOT_MODULE_PACKAGE_NAME,
                    "GeneratedAppGlideModule",
                )
            )
            .addModifiers(KModifier.INTERNAL)
            .addProperty("appGlideModule", data.name, KModifier.PRIVATE)
            .primaryConstructor(generateConstructor(data))
            .addFunction(generateRegisterComponents(data.allowedLibraryGlideModuleNames))
            .addFunction(generateApplyOptions())
            .addFunction(generateManifestParsingDisabled())
            .build()
    }

    private fun generateConstructor(data: AppGlideModuleData): FunSpec {
        val contextParameterBuilder =
            ParameterSpec.builder("context", AppGlideModuleConstants.CONTEXT_CLASS_NAME)
        if (!data.constructor.hasContext) {
            contextParameterBuilder.addAnnotation(
                AnnotationSpec.builder(ClassName("kotlin", "Suppress"))
                    .addMember("%S", "UNUSED_PARAMETER")
                    .build()
            )
        }

        return FunSpec.constructorBuilder()
            .addParameter(contextParameterBuilder.build())
            .addStatement(
                "appGlideModule = %T(${if (data.constructor.hasContext) "context" else ""})",
                data.name,
            )
            .build()

        // TODO(judds): Log the discovered modules here.
    }

    private fun generateRegisterComponents(allowedGlideModuleNames: List<String>) =
        FunSpec.builder("registerComponents")
            .addModifiers(KModifier.PUBLIC, KModifier.OVERRIDE)
            .addParameter("context", AppGlideModuleConstants.CONTEXT_CLASS_NAME)
            .addParameter("glide", ClassName(AppGlideModuleConstants.GLIDE_PACKAGE_NAME, "Glide"))
            .addParameter(
                "registry",
                ClassName(AppGlideModuleConstants.GLIDE_PACKAGE_NAME, "Registry"),
            )
            .apply {
                allowedGlideModuleNames.forEach {
                    addStatement(
                        "%T().registerComponents(context, glide, registry)",
                        ClassName.bestGuess(it),
                    )
                }
            }
            .addStatement("appGlideModule.registerComponents(context, glide, registry)")
            .build()

    private fun generateApplyOptions() =
        FunSpec.builder("applyOptions")
            .addModifiers(KModifier.PUBLIC, KModifier.OVERRIDE)
            .addParameter("context", AppGlideModuleConstants.CONTEXT_CLASS_NAME)
            .addParameter(
                "builder",
                ClassName(AppGlideModuleConstants.GLIDE_PACKAGE_NAME, "GlideBuilder"),
            )
            .addStatement("appGlideModule.applyOptions(context, builder)")
            .build()

    private fun generateManifestParsingDisabled() =
        FunSpec.builder("isManifestParsingEnabled")
            .addModifiers(KModifier.PUBLIC, KModifier.OVERRIDE)
            .returns(Boolean::class)
            .addStatement("return false")
            .build()
}
