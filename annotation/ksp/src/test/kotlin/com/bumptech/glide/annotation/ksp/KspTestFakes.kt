@file:Suppress("DEPRECATION")

package com.bumptech.glide.annotation.ksp

import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSBuiltIns
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.PlatformInfo
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.AnnotationUseSiteTarget
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.FunctionKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSDeclarationContainer
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunction
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSName
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSPropertyAccessor
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSReferenceElement
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeArgument
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.KSTypeReference
import com.google.devtools.ksp.symbol.KSValueArgument
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.KSVisitor
import com.google.devtools.ksp.symbol.Location
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.NonExistLocation
import com.google.devtools.ksp.symbol.Nullability
import com.google.devtools.ksp.symbol.Origin
import com.google.devtools.ksp.symbol.Variance
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

internal class FakeKSName(private val name: String) : KSName {
    override fun asString(): String = name

    override fun getQualifier(): String = name.substringBeforeLast('.', "")

    override fun getShortName(): String = name.substringAfterLast('.')

    override fun toString(): String = name
}

internal class FakeKSFile(
    override val fileName: String,
    override val filePath: String = "/src/$fileName",
    pkg: String = "",
) : KSFile {
    override val packageName: KSName = FakeKSName(pkg)
    override val declarations: Sequence<KSDeclaration> = emptySequence()
    override val annotations: Sequence<KSAnnotation> = emptySequence()
    override val origin: Origin = Origin.KOTLIN
    override val location: Location = FileLocation(filePath, 1)
    override val parent: KSNode? = null

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R = visitor.visitFile(this, data)

    override fun toString(): String = filePath
}

internal class FakeKSValueArgument(
    argName: String?,
    override val value: Any?,
    override val isSpread: Boolean = false,
) : KSValueArgument {
    override val name: KSName? = argName?.let(::FakeKSName)
    override val annotations: Sequence<KSAnnotation> = emptySequence()
    override val origin: Origin = Origin.KOTLIN
    override val location: Location = NonExistLocation
    override val parent: KSNode? = null

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitValueArgument(this, data)
}

internal class FakeKSAnnotation(
    override val annotationType: KSTypeReference,
    shortName: String = annotationType.resolve().declaration.simpleName.asString(),
    override val arguments: List<KSValueArgument> = emptyList(),
    override val defaultArguments: List<KSValueArgument> = emptyList(),
    override val useSiteTarget: AnnotationUseSiteTarget? = null,
) : KSAnnotation {
    override val shortName: KSName = FakeKSName(shortName)
    override val origin: Origin = Origin.KOTLIN
    override val location: Location = NonExistLocation
    override val parent: KSNode? = null

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitAnnotation(this, data)

    override fun toString(): String = "@${shortName.asString()}($arguments)"
}

internal class FakeKSType(
    override val declaration: KSDeclaration,
    override val isError: Boolean = false,
    override val arguments: List<KSTypeArgument> = emptyList(),
    override val nullability: Nullability = Nullability.NOT_NULL,
) : KSType {
    override val annotations: Sequence<KSAnnotation> = emptySequence()
    override val isFunctionType: Boolean = false
    override val isSuspendFunctionType: Boolean = false
    override val isMarkedNullable: Boolean = nullability == Nullability.NULLABLE

    override fun isAssignableFrom(that: KSType): Boolean = false

    override fun isMutabilityFlexible(): Boolean = false

    override fun isCovarianceFlexible(): Boolean = false

    override fun replace(arguments: List<KSTypeArgument>): KSType =
        FakeKSType(declaration, isError, arguments, nullability)

    override fun starProjection(): KSType = this

    override fun makeNullable(): KSType =
        FakeKSType(declaration, isError, arguments, Nullability.NULLABLE)

    override fun makeNotNullable(): KSType =
        FakeKSType(declaration, isError, arguments, Nullability.NOT_NULL)
}

internal class FakeKSTypeReference(private val resolver: () -> KSType) : KSTypeReference {
    constructor(type: KSType) : this({ type })

    override val element: KSReferenceElement? = null
    override val annotations: Sequence<KSAnnotation> = emptySequence()
    override val modifiers: Set<Modifier> = emptySet()
    override val origin: Origin = Origin.KOTLIN
    override val location: Location = NonExistLocation
    override val parent: KSNode? = null

    override fun resolve(): KSType = resolver()

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitTypeReference(this, data)
}

internal class FakeKSValueParameter(
    paramName: String,
    override val type: KSTypeReference,
    override val isVararg: Boolean = false,
    override val isNoInline: Boolean = false,
    override val isCrossInline: Boolean = false,
    override val isVal: Boolean = false,
    override val isVar: Boolean = false,
    override val hasDefault: Boolean = false,
) : KSValueParameter {
    override val name: KSName = FakeKSName(paramName)
    override val annotations: Sequence<KSAnnotation> = emptySequence()
    override val origin: Origin = Origin.KOTLIN
    override val location: Location = NonExistLocation
    override val parent: KSNode? = null

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitValueParameter(this, data)
}

internal class FakeKSFunctionDeclaration(
    name: String = "<init>",
    override val parameters: List<KSValueParameter> = emptyList(),
    override val returnType: KSTypeReference? = null,
    override val parentDeclaration: KSDeclaration? = null,
    override val modifiers: Set<Modifier> = emptySet(),
    override val origin: Origin = Origin.KOTLIN,
) : KSFunctionDeclaration {
    override val simpleName: KSName = FakeKSName(name)
    override val qualifiedName: KSName? = null
    override val packageName: KSName = FakeKSName("")
    override val typeParameters: List<KSTypeParameter> = emptyList()
    override val containingFile: KSFile? = null
    override val docString: String? = null
    override val functionKind: FunctionKind = FunctionKind.MEMBER
    override val isAbstract: Boolean = false
    override val extensionReceiver: KSTypeReference? = null
    override val declarations: Sequence<KSDeclaration> = emptySequence()
    override val annotations: Sequence<KSAnnotation> = emptySequence()
    override val location: Location = NonExistLocation
    override val parent: KSNode? = parentDeclaration
    override val isActual: Boolean = false
    override val isExpect: Boolean = false

    override fun findOverridee(): KSDeclaration? = null

    override fun asMemberOf(containing: KSType): KSFunction = error("asMemberOf not used in test")

    override fun findActuals(): Sequence<KSDeclaration> = emptySequence()

    override fun findExpects(): Sequence<KSDeclaration> = emptySequence()

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitFunctionDeclaration(this, data)
}

internal class FakeKSDeclaration(
    simpleName: String,
    qualifiedName: String? = simpleName,
    override val containingFile: KSFile? = null,
    annotationsList: List<KSAnnotation> = emptyList(),
    override val location: Location = NonExistLocation,
) : KSDeclaration {
    override val simpleName: KSName = FakeKSName(simpleName)
    override val qualifiedName: KSName? = qualifiedName?.let(::FakeKSName)
    override val packageName: KSName = FakeKSName(qualifiedName?.substringBeforeLast('.', "") ?: "")
    override val typeParameters: List<KSTypeParameter> = emptyList()
    override val parentDeclaration: KSDeclaration? = null
    override val docString: String? = null
    override val annotations: Sequence<KSAnnotation> = annotationsList.asSequence()
    override val modifiers: Set<Modifier> = emptySet()
    override val origin: Origin = Origin.KOTLIN
    override val parent: KSNode? = containingFile
    override val isActual: Boolean = false
    override val isExpect: Boolean = false

    override fun findActuals(): Sequence<KSDeclaration> = emptySequence()

    override fun findExpects(): Sequence<KSDeclaration> = emptySequence()

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitDeclaration(this, data)

    override fun toString(): String = qualifiedName?.asString() ?: simpleName.asString()
}

internal class FakeKSAnnotated(
    annotationsList: List<KSAnnotation> = emptyList(),
    override val location: Location = NonExistLocation,
) : KSAnnotated {
    override val annotations: Sequence<KSAnnotation> = annotationsList.asSequence()
    override val origin: Origin = Origin.KOTLIN
    override val parent: KSNode? = null

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitAnnotated(this, data)

    override fun toString(): String = "FakeKSAnnotated($location)"
}

internal class FakeKSClassDeclaration(
    simpleName: String,
    qualifiedName: String? = simpleName,
    override val classKind: ClassKind = ClassKind.CLASS,
    override val containingFile: KSFile? = null,
    override val location: Location =
        FileLocation(containingFile?.filePath ?: "/$simpleName.kt", 1),
    var superTypeRefs: List<KSTypeReference> = emptyList(),
    var annotationList: List<KSAnnotation> = emptyList(),
    var declarationList: List<KSDeclaration> = emptyList(),
    var isErrorType: Boolean = false,
    override val modifiers: Set<Modifier> = emptySet(),
    override val parentDeclaration: KSDeclaration? = null,
    override val isCompanionObject: Boolean = false,
    override val origin: Origin = Origin.KOTLIN,
) : KSClassDeclaration {
    override val simpleName: KSName = FakeKSName(simpleName)
    override val qualifiedName: KSName? = qualifiedName?.let(::FakeKSName)
    override val packageName: KSName = FakeKSName(qualifiedName?.substringBeforeLast('.', "") ?: "")
    override val typeParameters: List<KSTypeParameter> = emptyList()
    override val docString: String? = null
    override val primaryConstructor: KSFunctionDeclaration? = null
    override val superTypes: Sequence<KSTypeReference>
        get() = superTypeRefs.asSequence()

    override val declarations: Sequence<KSDeclaration>
        get() = declarationList.asSequence()

    override val annotations: Sequence<KSAnnotation>
        get() = annotationList.asSequence()

    override val parent: KSNode? = parentDeclaration ?: containingFile
    override val isActual: Boolean = false
    override val isExpect: Boolean = false

    override fun getSealedSubclasses(): Sequence<KSClassDeclaration> = emptySequence()

    override fun getAllFunctions(): Sequence<KSFunctionDeclaration> =
        declarationList.filterIsInstance<KSFunctionDeclaration>().asSequence()

    override fun getAllProperties(): Sequence<KSPropertyDeclaration> = emptySequence()

    override fun asType(typeArguments: List<KSTypeArgument>): KSType =
        FakeKSType(this, isError = isErrorType, arguments = typeArguments)

    override fun asStarProjectedType(): KSType = FakeKSType(this, isError = isErrorType)

    override fun findActuals(): Sequence<KSDeclaration> = emptySequence()

    override fun findExpects(): Sequence<KSDeclaration> = emptySequence()

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitClassDeclaration(this, data)

    override fun toString(): String = qualifiedName?.asString() ?: simpleName.asString()
}

internal class FakeKSTypeAlias(
    simpleName: String,
    qualifiedName: String? = simpleName,
    var targetTypeRef: KSTypeReference,
    override val containingFile: KSFile? = null,
    override val modifiers: Set<Modifier> = emptySet(),
    override val parentDeclaration: KSDeclaration? = null,
    override val location: Location = NonExistLocation,
) : KSTypeAlias {
    override val name: KSName = FakeKSName(simpleName)
    override val simpleName: KSName = name
    override val qualifiedName: KSName? = qualifiedName?.let(::FakeKSName)
    override val packageName: KSName = FakeKSName(qualifiedName?.substringBeforeLast('.', "") ?: "")
    override val type: KSTypeReference
        get() = targetTypeRef

    override val typeParameters: List<KSTypeParameter> = emptyList()
    override val docString: String? = null
    override val annotations: Sequence<KSAnnotation> = emptySequence()
    override val origin: Origin = Origin.KOTLIN
    override val parent: KSNode? = parentDeclaration ?: containingFile
    override val isActual: Boolean = false
    override val isExpect: Boolean = false

    override fun findActuals(): Sequence<KSDeclaration> = emptySequence()

    override fun findExpects(): Sequence<KSDeclaration> = emptySequence()

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R =
        visitor.visitTypeAlias(this, data)

    override fun toString(): String = qualifiedName?.asString() ?: simpleName.asString()
}

internal class FakeKSPLogger : KSPLogger {
    val loggingMessages = mutableListOf<String>()
    val infoMessages = mutableListOf<String>()
    val warnMessages = mutableListOf<String>()
    val errorMessages = mutableListOf<String>()
    val exceptions = mutableListOf<Throwable>()

    override fun logging(message: String, symbol: KSNode?) {
        loggingMessages += message
    }

    override fun info(message: String, symbol: KSNode?) {
        infoMessages += message
    }

    override fun warn(message: String, symbol: KSNode?) {
        warnMessages += message
    }

    override fun error(message: String, symbol: KSNode?) {
        errorMessages += message
    }

    override fun exception(e: Throwable) {
        exceptions += e
    }
}

internal data class RecordedGeneratedFile(
    val dependencies: Dependencies,
    val packageName: String,
    val fileName: String,
    val extensionName: String,
    private val stream: ByteArrayOutputStream,
) {
    val content: String
        get() = stream.toString(Charsets.UTF_8)
}

internal class FakeCodeGenerator : CodeGenerator {
    val files = mutableListOf<RecordedGeneratedFile>()

    override val generatedFile: Collection<File> = emptyList()

    override fun createNewFile(
        dependencies: Dependencies,
        packageName: String,
        fileName: String,
        extensionName: String,
    ): OutputStream {
        val out = ByteArrayOutputStream()
        files += RecordedGeneratedFile(dependencies, packageName, fileName, extensionName, out)
        return out
    }

    override fun createNewFileByPath(
        dependencies: Dependencies,
        path: String,
        extensionName: String,
    ): OutputStream = error("createNewFileByPath not expected")

    override fun associate(
        sources: List<KSFile>,
        packageName: String,
        fileName: String,
        extensionName: String,
    ) = Unit

    override fun associateByPath(sources: List<KSFile>, path: String, extensionName: String) = Unit

    override fun associateWithClasses(
        classes: List<KSClassDeclaration>,
        packageName: String,
        fileName: String,
        extensionName: String,
    ) = Unit
}

@OptIn(KspExperimental::class)
internal class FakeResolver(
    private val symbolsProvider: (String) -> Sequence<KSAnnotated> = { emptySequence() },
    private val declarationsByPackage: Map<String, List<KSDeclaration>> = emptyMap(),
    private val classDeclarationsByName: Map<String, KSClassDeclaration> = emptyMap(),
) : Resolver {
    override fun getSymbolsWithAnnotation(
        annotationName: String,
        inDepth: Boolean,
    ): Sequence<KSAnnotated> = symbolsProvider(annotationName)

    override fun getDeclarationsFromPackage(packageName: String): Sequence<KSDeclaration> =
        (declarationsByPackage[packageName] ?: emptyList()).asSequence()

    override fun getNewFiles(): Sequence<KSFile> = emptySequence()

    override fun getAllFiles(): Sequence<KSFile> = emptySequence()

    override fun getClassDeclarationByName(name: KSName): KSClassDeclaration? =
        classDeclarationsByName[name.asString()]

    override fun getFunctionDeclarationsByName(
        name: KSName,
        includeTopLevel: Boolean,
    ): Sequence<KSFunctionDeclaration> = emptySequence()

    override fun getPropertyDeclarationByName(
        name: KSName,
        includeTopLevel: Boolean,
    ): KSPropertyDeclaration? = null

    override fun getTypeArgument(typeRef: KSTypeReference, variance: Variance): KSTypeArgument =
        error("unused")

    override fun getKSNameFromString(name: String): KSName = FakeKSName(name)

    override fun createKSTypeReferenceFromKSType(type: KSType): KSTypeReference =
        FakeKSTypeReference(type)

    override val builtIns: KSBuiltIns
        get() = error("unused")

    override fun mapToJvmSignature(declaration: KSDeclaration): String? = null

    override fun overrides(overrider: KSDeclaration, overridee: KSDeclaration): Boolean = false

    override fun overrides(
        overrider: KSDeclaration,
        overridee: KSDeclaration,
        containingClass: KSClassDeclaration,
    ): Boolean = false

    override fun getJvmName(declaration: KSFunctionDeclaration): String? = null

    override fun getJvmName(accessor: KSPropertyAccessor): String? = null

    override fun getOwnerJvmClassName(declaration: KSPropertyDeclaration): String? = null

    override fun getOwnerJvmClassName(declaration: KSFunctionDeclaration): String? = null

    override fun getJvmCheckedException(function: KSFunctionDeclaration): Sequence<KSType> =
        emptySequence()

    override fun getJvmCheckedException(accessor: KSPropertyAccessor): Sequence<KSType> =
        emptySequence()

    override fun mapJavaNameToKotlin(javaName: KSName): KSName? = null

    override fun mapKotlinNameToJava(kotlinName: KSName): KSName? = null

    override fun getDeclarationsInSourceOrder(
        container: KSDeclarationContainer
    ): Sequence<KSDeclaration> = container.declarations

    override fun effectiveJavaModifiers(declaration: KSDeclaration): Set<Modifier> = emptySet()

    override fun getJavaWildcard(reference: KSTypeReference): KSTypeReference = reference

    override fun isJavaRawType(type: KSType): Boolean = false

    override fun getPackageAnnotations(packageName: String): Sequence<KSAnnotation> =
        emptySequence()

    override fun getPackagesWithAnnotation(annotationName: String): Sequence<String> =
        emptySequence()

    override fun getModuleName(): KSName = FakeKSName("test-module")
}

internal object KspFixtures {
    val appGlideModuleClass =
        FakeKSClassDeclaration(
            simpleName = "AppGlideModule",
            qualifiedName = "com.bumptech.glide.module.AppGlideModule",
        )

    val libraryGlideModuleClass =
        FakeKSClassDeclaration(
            simpleName = "LibraryGlideModule",
            qualifiedName = "com.bumptech.glide.module.LibraryGlideModule",
        )

    val contextClass =
        FakeKSClassDeclaration(simpleName = "Context", qualifiedName = "android.content.Context")

    val glideModuleAnnotationClass =
        FakeKSClassDeclaration(
            simpleName = "GlideModule",
            qualifiedName = "com.bumptech.glide.annotation.GlideModule",
            classKind = ClassKind.ANNOTATION_CLASS,
        )

    val excludesAnnotationClass =
        FakeKSClassDeclaration(
            simpleName = "Excludes",
            qualifiedName = "com.bumptech.glide.annotation.Excludes",
            classKind = ClassKind.ANNOTATION_CLASS,
        )

    val javaIndexAnnotationClass =
        FakeKSClassDeclaration(
            simpleName = "Index",
            qualifiedName = "com.bumptech.glide.annotation.compiler.Index",
            classKind = ClassKind.ANNOTATION_CLASS,
        )

    val kspIndexAnnotationClass =
        FakeKSClassDeclaration(
            simpleName = "Index",
            qualifiedName = "com.bumptech.glide.annotation.ksp.Index",
            classKind = ClassKind.ANNOTATION_CLASS,
        )

    fun createEnvironment(
        codeGenerator: CodeGenerator = FakeCodeGenerator(),
        logger: KSPLogger = FakeKSPLogger(),
    ): SymbolProcessorEnvironment =
        SymbolProcessorEnvironment(
            options = emptyMap(),
            kotlinVersion = KotlinVersion.CURRENT,
            codeGenerator = codeGenerator,
            logger = logger,
            apiVersion = KotlinVersion.CURRENT,
            compilerVersion = KotlinVersion.CURRENT,
            platforms = emptyList<PlatformInfo>(),
            kspVersion = KotlinVersion.CURRENT,
        )

    fun glideModuleAnnotation(): KSAnnotation =
        FakeKSAnnotation(FakeKSTypeReference(FakeKSType(glideModuleAnnotationClass)))

    fun excludesAnnotation(
        arguments: List<KSValueArgument> = emptyList(),
        defaultArguments: List<KSValueArgument> = emptyList(),
    ): KSAnnotation =
        FakeKSAnnotation(
            annotationType = FakeKSTypeReference(FakeKSType(excludesAnnotationClass)),
            shortName = "Excludes",
            arguments = arguments,
            defaultArguments = defaultArguments,
        )

    fun javaIndexAnnotation(
        arguments: List<KSValueArgument> = emptyList(),
        defaultArguments: List<KSValueArgument> = emptyList(),
    ): KSAnnotation =
        FakeKSAnnotation(
            annotationType = FakeKSTypeReference(FakeKSType(javaIndexAnnotationClass)),
            shortName = "Index",
            arguments = arguments,
            defaultArguments = defaultArguments,
        )

    fun kspIndexAnnotation(
        arguments: List<KSValueArgument> = emptyList(),
        defaultArguments: List<KSValueArgument> = emptyList(),
    ): KSAnnotation =
        FakeKSAnnotation(
            annotationType = FakeKSTypeReference(FakeKSType(kspIndexAnnotationClass)),
            shortName = "Index",
            arguments = arguments,
            defaultArguments = defaultArguments,
        )

    fun noArgConstructor(
        owner: KSDeclaration? = null,
        modifiers: Set<Modifier> = emptySet(),
        origin: Origin = Origin.KOTLIN,
    ): KSFunctionDeclaration =
        FakeKSFunctionDeclaration(
            name = "<init>",
            parameters = emptyList(),
            parentDeclaration = owner,
            modifiers = modifiers,
            origin = origin,
        )

    fun contextConstructor(
        owner: KSDeclaration? = null,
        modifiers: Set<Modifier> = emptySet(),
        origin: Origin = Origin.KOTLIN,
    ): KSFunctionDeclaration =
        FakeKSFunctionDeclaration(
            name = "<init>",
            parameters =
                listOf(
                    FakeKSValueParameter(
                        paramName = "context",
                        type = FakeKSTypeReference(FakeKSType(contextClass)),
                    )
                ),
            parentDeclaration = owner,
            modifiers = modifiers,
            origin = origin,
        )

    fun intConstructor(owner: KSDeclaration? = null): KSFunctionDeclaration =
        FakeKSFunctionDeclaration(
            name = "<init>",
            parameters =
                listOf(
                    FakeKSValueParameter(
                        paramName = "value",
                        type =
                            FakeKSTypeReference(
                                FakeKSType(
                                    FakeKSClassDeclaration(
                                        simpleName = "Int",
                                        qualifiedName = "kotlin.Int",
                                    )
                                )
                            ),
                    )
                ),
            parentDeclaration = owner,
        )

    fun appGlideModuleDeclaration(
        qualifiedName: String? = "com.example.AppModule",
        simpleName: String = qualifiedName?.substringAfterLast('.') ?: "AppModule",
        containingFile: KSFile? = FakeKSFile("$simpleName.kt"),
        annotations: List<KSAnnotation> = listOf(glideModuleAnnotation()),
        constructors: List<KSFunctionDeclaration>? = null,
        classKind: ClassKind = ClassKind.CLASS,
        modifiers: Set<Modifier> = emptySet(),
        parentDeclaration: KSDeclaration? = null,
        isCompanionObject: Boolean = false,
        origin: Origin = Origin.KOTLIN,
    ): FakeKSClassDeclaration {
        val decl =
            FakeKSClassDeclaration(
                simpleName = simpleName,
                qualifiedName = qualifiedName,
                classKind = classKind,
                containingFile = containingFile,
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(appGlideModuleClass))),
                annotationList = annotations,
                modifiers = modifiers,
                parentDeclaration = parentDeclaration,
                isCompanionObject = isCompanionObject,
                origin = origin,
            )
        decl.declarationList = constructors ?: listOf(noArgConstructor(decl))
        return decl
    }

    fun libraryGlideModuleDeclaration(
        qualifiedName: String? = "com.example.LibraryModule",
        simpleName: String = qualifiedName?.substringAfterLast('.') ?: "LibraryModule",
        containingFile: KSFile? = FakeKSFile("$simpleName.kt"),
        annotations: List<KSAnnotation> = listOf(glideModuleAnnotation()),
        constructors: List<KSFunctionDeclaration>? = null,
        classKind: ClassKind = ClassKind.CLASS,
        modifiers: Set<Modifier> = emptySet(),
        parentDeclaration: KSDeclaration? = null,
        isCompanionObject: Boolean = false,
        origin: Origin = Origin.KOTLIN,
    ): FakeKSClassDeclaration {
        val decl =
            FakeKSClassDeclaration(
                simpleName = simpleName,
                qualifiedName = qualifiedName,
                classKind = classKind,
                containingFile = containingFile,
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(libraryGlideModuleClass))),
                annotationList = annotations,
                modifiers = modifiers,
                parentDeclaration = parentDeclaration,
                isCompanionObject = isCompanionObject,
                origin = origin,
            )
        decl.declarationList = constructors ?: listOf(noArgConstructor(decl))
        return decl
    }
}
