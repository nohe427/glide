package com.bumptech.glide.annotation.ksp

import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSNode

object ModuleParser {

    internal data class GlideModules(
        val appModules: List<KSClassDeclaration>,
        val libraryModules: List<KSClassDeclaration>,
    )

    internal fun extractGlideModules(annotatedModules: List<KSNode>): GlideModules {
        val appAndLibraryModuleNames =
            listOf(APP_MODULE_QUALIFIED_NAME, LIBRARY_MODULE_QUALIFIED_NAME)
        val modulesBySuperType: Map<String?, List<KSClassDeclaration>> =
            annotatedModules.filterIsInstance<KSClassDeclaration>().groupBy { classDeclaration ->
                appAndLibraryModuleNames.firstOrNull { classDeclaration.hasSuperType(it) }
            }

        val (appModules, libraryModules) =
            appAndLibraryModuleNames.map {
                (modulesBySuperType[it] ?: emptyList()).sortedDeterministically()
            }
        return GlideModules(appModules, libraryModules)
    }

    private class IdentityKey(val value: Any) {
        override fun equals(other: Any?): Boolean = other is IdentityKey && value === other.value

        override fun hashCode(): Int = System.identityHashCode(value)
    }

    private fun KSClassDeclaration.hasSuperType(
        superTypeQualifiedName: String,
        visited: MutableSet<Any> = mutableSetOf(),
    ): Boolean {
        val key: Any = qualifiedName?.asString() ?: IdentityKey(this)
        if (!visited.add(key)) {
            return false
        }
        val superDeclarations =
            superTypes.map { superType -> superType.resolve().declaration }.toList()
        val hasInDirectParent =
            superDeclarations
                .mapNotNull { it.qualifiedName?.asString() }
                .contains(superTypeQualifiedName)
        return if (hasInDirectParent) {
            true
        } else {
            superDeclarations.filterIsInstance(KSClassDeclaration::class.java).any {
                it.hasSuperType(superTypeQualifiedName, visited)
            }
        }
    }

    private const val APP_MODULE_QUALIFIED_NAME = "com.bumptech.glide.module.AppGlideModule"
    private const val LIBRARY_MODULE_QUALIFIED_NAME = "com.bumptech.glide.module.LibraryGlideModule"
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
