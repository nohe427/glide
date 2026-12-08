package com.bumptech.glide.annotation.ksp

import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Origin
import com.google.devtools.ksp.symbol.Visibility

object ModuleParser {

    internal enum class ModuleKind {
        APP,
        LIBRARY,
    }

    internal data class GlideModules(
        val appModules: List<KSClassDeclaration>,
        val libraryModules: List<KSClassDeclaration>,
    )

    internal data class PartitionedGlideModules(
        val appModules: List<KSClassDeclaration>,
        val libraryModules: List<KSClassDeclaration>,
        val nonModuleNodes: List<KSAnnotated>,
    )

    internal fun extractGlideModules(annotatedModules: List<KSNode>): GlideModules {
        val partitioned = partitionGlideModules(annotatedModules)
        return GlideModules(partitioned.appModules, partitioned.libraryModules)
    }

    internal fun partitionGlideModules(annotatedModules: List<KSNode>): PartitionedGlideModules {
        val appModules = mutableListOf<KSClassDeclaration>()
        val libraryModules = mutableListOf<KSClassDeclaration>()
        val nonModuleNodes = mutableListOf<KSAnnotated>()
        for (node in annotatedModules) {
            if (node is KSClassDeclaration) {
                when (classifyModuleKind(node)) {
                    ModuleKind.APP -> appModules.add(node)
                    ModuleKind.LIBRARY -> libraryModules.add(node)
                    null -> nonModuleNodes.add(node)
                }
            } else if (node is KSAnnotated) {
                nonModuleNodes.add(node)
            }
        }
        return PartitionedGlideModules(
            appModules = appModules.sortedDeterministically(),
            libraryModules = libraryModules.sortedDeterministically(),
            nonModuleNodes = nonModuleNodes,
        )
    }

    internal fun classifyModuleKind(declaration: KSDeclaration): ModuleKind? {
        val unwrapped = declaration.unwrapTypeAlias() as? KSClassDeclaration
        val qualifiedNameString = unwrapped?.qualifiedName?.asString()
        return if (
            unwrapped == null ||
                qualifiedNameString == APP_MODULE_QUALIFIED_NAME ||
                qualifiedNameString == LIBRARY_MODULE_QUALIFIED_NAME
        ) {
            null
        } else {
            unwrapped.resolveSuperModuleKind()
        }
    }

    private fun KSClassDeclaration.resolveSuperModuleKind(
        visited: MutableSet<Any> = mutableSetOf()
    ): ModuleKind? {
        val key: Any = qualifiedName?.asString() ?: IdentityKey(this)
        if (!visited.add(key)) {
            return null
        }
        var detectedKind: ModuleKind? = null
        val iterator = superTypes.iterator()
        while (iterator.hasNext() && detectedKind != ModuleKind.APP) {
            val superDeclaration = iterator.next().resolve().declaration.unwrapTypeAlias()
            val superQualifiedName = superDeclaration.qualifiedName?.asString()
            when {
                superQualifiedName == APP_MODULE_QUALIFIED_NAME -> detectedKind = ModuleKind.APP
                superQualifiedName == LIBRARY_MODULE_QUALIFIED_NAME ->
                    detectedKind = ModuleKind.LIBRARY
                superQualifiedName == "kotlin.Any" || superQualifiedName == "java.lang.Object" ->
                    Unit
                superDeclaration is KSClassDeclaration -> {
                    val nestedKind = superDeclaration.resolveSuperModuleKind(visited)
                    if (nestedKind != null) {
                        detectedKind = nestedKind
                    }
                }
            }
        }
        return detectedKind
    }

    private const val APP_MODULE_QUALIFIED_NAME = "com.bumptech.glide.module.AppGlideModule"
    private const val LIBRARY_MODULE_QUALIFIED_NAME = "com.bumptech.glide.module.LibraryGlideModule"
}

private class IdentityKey(val value: Any) {
    override fun equals(other: Any?): Boolean = other is IdentityKey && value === other.value

    override fun hashCode(): Int = System.identityHashCode(value)
}

internal fun KSDeclaration.unwrapTypeAlias(): KSDeclaration {
    var current: KSDeclaration = this
    var visited: MutableSet<Any>? = null
    while (current is KSTypeAlias) {
        val key: Any = current.qualifiedName?.asString() ?: IdentityKey(current)
        val seen = visited ?: mutableSetOf<Any>().also { visited = it }
        if (!seen.add(key)) {
            return current
        }
        current = current.type.resolve().declaration
    }
    return current
}

internal fun KSClassDeclaration.isInSameModule(): Boolean =
    containingFile != null && origin != Origin.KOTLIN_LIB && origin != Origin.JAVA_LIB

internal fun validateGlideModuleClass(
    classDeclaration: KSClassDeclaration,
    moduleKindLabel: String,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
) {
    val displayName =
        classDeclaration.qualifiedName?.asString()
            ?: throw InvalidGlideSourceException(
                "$moduleKindLabel ${classDeclaration.simpleName.asString()} at " +
                    "${classDeclaration.location} must have a qualified name."
            )
    val errorMessage =
        classDeclaration.validationErrorMessage(
            displayName = displayName,
            allowInternal = allowInternal,
            allowSamePackageJava = allowSamePackageJava,
        )
    if (errorMessage != null) {
        throw InvalidGlideSourceException(errorMessage)
    }
}

private fun KSClassDeclaration.validationErrorMessage(
    displayName: String,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
): String? {
    val invalidModifierReason = invalidClassReason()
    if (invalidModifierReason != null) {
        return "@GlideModule annotated class $displayName at $location " +
            "must be a concrete, non-inner class (found $invalidModifierReason)."
    }
    val visibilityReason =
        inaccessibleReason(
            allowInternal = allowInternal,
            allowSamePackageJava = allowSamePackageJava,
        )
    return visibilityReason?.let { reason ->
        "@GlideModule annotated class $displayName at $location " +
            "must be accessible from ${AppGlideModuleConstants.GLIDE_PACKAGE_NAME}." +
            "GeneratedAppGlideModuleImpl ($reason)."
    }
}

internal fun validateLibraryGlideModule(
    libraryModule: KSClassDeclaration,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
) {
    validateGlideModuleClass(
        classDeclaration = libraryModule,
        moduleKindLabel = "LibraryGlideModule",
        allowInternal = allowInternal,
        allowSamePackageJava = allowSamePackageJava,
    )
    val hasAccessibleNoArgConstructor =
        libraryModule.getConstructors().any { constructor ->
            constructor.parameters.isEmpty() &&
                constructor.isAccessibleFromGeneratedModule(
                    owner = libraryModule,
                    allowInternal = allowInternal,
                    allowSamePackageJava = allowSamePackageJava,
                )
        }
    if (!hasAccessibleNoArgConstructor) {
        val displayName =
            libraryModule.qualifiedName?.asString() ?: libraryModule.simpleName.asString()
        throw InvalidGlideSourceException(
            "LibraryGlideModule $displayName at ${libraryModule.location} " +
                "must have an accessible zero-argument constructor."
        )
    }
}

internal fun KSClassDeclaration.requiresSameModuleInternal(): Boolean {
    val classRequiresInternal =
        inaccessibleReason(allowInternal = false, allowSamePackageJava = false) != null
    val constructorRequiresInternal =
        getConstructors().none { constructor ->
            constructor.parameters.isEmpty() &&
                constructor.isAccessibleFromGeneratedModule(
                    owner = this,
                    allowInternal = false,
                    allowSamePackageJava = false,
                )
        }
    return classRequiresInternal || constructorRequiresInternal
}

internal fun KSFunctionDeclaration.isAccessibleFromGeneratedModule(
    owner: KSClassDeclaration,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
): Boolean =
    when (getVisibility()) {
        Visibility.PUBLIC -> true
        Visibility.INTERNAL -> allowInternal
        Visibility.JAVA_PACKAGE ->
            allowSamePackageJava &&
                owner.packageName.asString() == AppGlideModuleConstants.GLIDE_PACKAGE_NAME
        Visibility.PRIVATE,
        Visibility.PROTECTED,
        Visibility.LOCAL -> false
    }

private fun KSClassDeclaration.invalidClassReason(): String? =
    when {
        isCompanionObject -> "companion object"
        classKind != ClassKind.CLASS -> classKind.name.lowercase().replace('_', ' ')
        Modifier.INNER in modifiers -> "inner class"
        Modifier.ABSTRACT in modifiers -> "abstract class"
        Modifier.SEALED in modifiers -> "sealed class"
        else -> null
    }

private fun KSClassDeclaration.inaccessibleReason(
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
): String? {
    var current: KSDeclaration? = this
    while (current is KSClassDeclaration) {
        val reason = current.declarationVisibilityIssue(allowInternal, allowSamePackageJava)
        if (reason != null) {
            return if (current === this) {
                reason
            } else {
                val enclosingName =
                    current.qualifiedName?.asString() ?: current.simpleName.asString()
                "enclosing class $enclosingName is $reason"
            }
        }
        current = current.parentDeclaration
    }
    return if (current != null) "local or non-top-level declaration" else null
}

private fun KSDeclaration.declarationVisibilityIssue(
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
): String? =
    when (getVisibility()) {
        Visibility.PUBLIC -> null
        Visibility.INTERNAL -> if (allowInternal) null else "internal"
        Visibility.JAVA_PACKAGE ->
            if (
                allowSamePackageJava &&
                    packageName.asString() == AppGlideModuleConstants.GLIDE_PACKAGE_NAME
            ) {
                null
            } else {
                "package-private"
            }
        Visibility.PRIVATE -> "private"
        Visibility.PROTECTED -> "protected"
        Visibility.LOCAL -> "local"
    }

private val KS_ANNOTATED_COMPARATOR: Comparator<KSAnnotated> =
    compareBy(
        {
            val declaration = it as? KSDeclaration
            declaration?.qualifiedName?.asString() ?: declaration?.simpleName?.asString() ?: ""
        },
        { (it as? KSDeclaration)?.simpleName?.asString() ?: "" },
        { (it as? KSDeclaration)?.containingFile?.filePath ?: "" },
        { it.location.toString() },
    )

/**
 * Returns elements sorted deterministically by qualified name (falling back to simple name), file
 * path, and source location so KSP symbol iteration order cannot cause nondeterminism.
 */
internal fun <T : KSAnnotated> Iterable<T>.sortedDeterministically(): List<T> =
    sortedWith(KS_ANNOTATED_COMPARATOR)
