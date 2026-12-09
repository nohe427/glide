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
                superDeclaration is KSClassDeclaration &&
                    superDeclaration.classKind == ClassKind.CLASS -> {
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

private const val REQUIRES_SAME_MODULE_VISIBILITY = ""

internal fun validateGlideModuleClass(
    classDeclaration: KSClassDeclaration,
    moduleKindLabel: String,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
) {
    val displayName = classDeclaration.requireModuleNameAndModifiers(moduleKindLabel)
    classDeclaration.validateClassVisibility(
        displayName = displayName,
        allowInternal = allowInternal,
        allowSamePackageJava = allowSamePackageJava,
    )
}

internal fun validateLibraryGlideModule(
    libraryModule: KSClassDeclaration,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
    deferIfSameModule: Boolean = false,
): String? {
    val qualifiedName = libraryModule.requireModuleNameAndModifiers("LibraryGlideModule")
    val classRequiresSameModule =
        libraryModule.validateClassVisibility(
            displayName = qualifiedName,
            allowInternal = allowInternal,
            allowSamePackageJava = allowSamePackageJava,
        )
    var hasAccessibleNoArgConstructor = false
    var hasCrossModuleNoArgConstructor = false
    val constructors = libraryModule.getConstructors().iterator()
    while (constructors.hasNext() && !hasCrossModuleNoArgConstructor) {
        val constructor = constructors.next()
        if (constructor.parameters.isEmpty()) {
            val issue =
                constructor.declarationVisibilityIssue(
                    allowInternal = allowInternal,
                    allowSamePackageJava = allowSamePackageJava,
                    packageOwner = libraryModule,
                )
            if (issue == null) {
                hasAccessibleNoArgConstructor = true
                hasCrossModuleNoArgConstructor = true
            } else if (issue.isEmpty()) {
                hasAccessibleNoArgConstructor = true
            }
        }
    }
    if (!hasAccessibleNoArgConstructor) {
        throw InvalidGlideSourceException(
            "LibraryGlideModule $qualifiedName at ${libraryModule.location} " +
                "must have an accessible zero-argument constructor."
        )
    }
    val requiresSameModule = classRequiresSameModule || !hasCrossModuleNoArgConstructor
    return if (deferIfSameModule && requiresSameModule) null else qualifiedName
}

internal fun KSFunctionDeclaration.isAccessibleFromGeneratedModule(
    owner: KSClassDeclaration,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
): Boolean {
    val issue =
        declarationVisibilityIssue(
            allowInternal = allowInternal,
            allowSamePackageJava = allowSamePackageJava,
            packageOwner = owner,
        )
    return issue == null || issue.isEmpty()
}

private fun KSClassDeclaration.requireModuleNameAndModifiers(moduleKindLabel: String): String {
    val displayName =
        qualifiedName?.asString()
            ?: throw InvalidGlideSourceException(
                "$moduleKindLabel ${simpleName.asString()} at $location " +
                    "must have a qualified name."
            )
    val invalidModifierReason =
        when {
            isCompanionObject -> "companion object"
            classKind != ClassKind.CLASS -> classKind.name.lowercase().replace('_', ' ')
            Modifier.INNER in modifiers -> "inner class"
            Modifier.ABSTRACT in modifiers -> "abstract class"
            Modifier.SEALED in modifiers -> "sealed class"
            else -> null
        }
    if (invalidModifierReason != null) {
        throw InvalidGlideSourceException(
            "@GlideModule annotated class $displayName at $location " +
                "must be a concrete, non-inner class (found $invalidModifierReason)."
        )
    }
    return displayName
}

/**
 * Validates that this class and its enclosing declarations are accessible from
 * `GeneratedAppGlideModuleImpl`, returning `true` when accessibility relies on same-module
 * visibility.
 */
private fun KSClassDeclaration.validateClassVisibility(
    displayName: String,
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
): Boolean {
    var requiresSameModule = false
    var errorReason: String? = null
    var current: KSDeclaration? = this
    while (current is KSClassDeclaration && errorReason == null) {
        val issue = current.declarationVisibilityIssue(allowInternal, allowSamePackageJava)
        when {
            issue == null -> Unit
            issue.isEmpty() -> requiresSameModule = true
            current === this -> errorReason = issue
            else -> {
                val enclosingName =
                    current.qualifiedName?.asString() ?: current.simpleName.asString()
                errorReason = "enclosing class $enclosingName is $issue"
            }
        }
        current = current.parentDeclaration
    }
    if (errorReason == null && current != null) {
        errorReason = "local or non-top-level declaration"
    }
    if (errorReason != null) {
        throw InvalidGlideSourceException(
            "@GlideModule annotated class $displayName at $location " +
                "must be accessible from ${AppGlideModuleConstants.GLIDE_PACKAGE_NAME}." +
                "GeneratedAppGlideModuleImpl ($errorReason)."
        )
    }
    return requiresSameModule
}

private fun KSDeclaration.declarationVisibilityIssue(
    allowInternal: Boolean,
    allowSamePackageJava: Boolean,
    packageOwner: KSDeclaration = this,
): String? =
    when (getVisibility()) {
        Visibility.PUBLIC -> null
        Visibility.INTERNAL -> if (allowInternal) REQUIRES_SAME_MODULE_VISIBILITY else "internal"
        Visibility.JAVA_PACKAGE ->
            if (packageOwner.packageName.asString() == AppGlideModuleConstants.GLIDE_PACKAGE_NAME) {
                if (allowSamePackageJava) REQUIRES_SAME_MODULE_VISIBILITY else "package-private"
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
    when {
        this is Collection<T> && isEmpty() -> emptyList()
        this is Collection<T> && size == 1 -> listOf(first())
        else -> sortedWith(KS_ANNOTATED_COMPARATOR)
    }

internal fun <T : KSAnnotated> Sequence<T>.sortedDeterministically(): List<T> {
    val list = toMutableList()
    if (list.size > 1) {
        list.sortWith(KS_ANNOTATED_COMPARATOR)
    }
    return list
}
