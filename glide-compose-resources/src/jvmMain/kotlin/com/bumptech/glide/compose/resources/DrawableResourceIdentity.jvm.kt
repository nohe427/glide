@file:OptIn(InternalResourceApi::class)

package com.bumptech.glide.compose.resources

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import org.jetbrains.compose.resources.DensityQualifier
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.LanguageQualifier
import org.jetbrains.compose.resources.Qualifier
import org.jetbrains.compose.resources.RegionQualifier
import org.jetbrains.compose.resources.Resource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.ResourceItem
import org.jetbrains.compose.resources.ScriptQualifier
import org.jetbrains.compose.resources.ThemeQualifier

internal actual fun resolveDrawableResourceIdentity(
    resource: DrawableResource
): DrawableResourceIdentity? {
    val id = JvmReflectionCache.id.read(resource)
    val items = JvmReflectionCache.items.read(resource)
    var resolved: DrawableResourceIdentity? = null
    if (id != null && items != null) {
        val canonicalItems = ArrayList<String>(items.size)
        var allValid = true
        for (item in items) {
            val formatted = formatJvmResourceItem(item)
            if (formatted == null) {
                allValid = false
                break
            }
            canonicalItems.add(formatted)
        }
        if (allValid) {
            if (canonicalItems.size > 1) {
                canonicalItems.sort()
            }
            resolved = DrawableResourceIdentity(id = id, itemsCanonical = canonicalItems)
        }
    }
    return resolved
}

internal actual fun resolveQualifiersFromEnvironment(
    environment: ResourceEnvironment
): DrawableResourceQualifiers? {
    val language = JvmReflectionCache.language.read(environment)
    val script = JvmReflectionCache.script.read(environment)
    val region = JvmReflectionCache.region.read(environment)
    val theme = JvmReflectionCache.theme.read(environment)
    val density = JvmReflectionCache.density.read(environment)
    val hasLocale = language != null && script != null && region != null
    return if (hasLocale && theme != null && density != null) {
        DrawableResourceQualifiers(
            densityDpi = density.dpi,
            isDarkTheme = theme == ThemeQualifier.DARK,
            language = language.language,
            script = script.script,
            region = region.region,
        )
    } else {
        null
    }
}

private fun formatJvmResourceItem(item: ResourceItem): String? {
    val qualifiers = JvmReflectionCache.itemQualifiers.read(item)
    val path = JvmReflectionCache.itemPath.read(item)
    val offset = JvmReflectionCache.itemOffset.read(item)
    val size = JvmReflectionCache.itemSize.read(item)
    val hasMetadata = qualifiers != null && path != null
    return if (hasMetadata && offset != null && size != null) {
        formatCanonicalResourceItem(
            qualifiers = qualifiers,
            path = path,
            offset = offset,
            size = size,
        )
    } else {
        null
    }
}

private class JvmMemberAccessor<T : Any, R>(
    private val method: Method?,
    private val field: Field?,
) {
    fun read(target: T): R? {
        val raw =
            try {
                when {
                    method != null -> method.invoke(target)
                    field != null -> field.get(target)
                    else -> null
                }
            } catch (_: ReflectiveOperationException) {
                null
            } catch (_: SecurityException) {
                null
            }
        @Suppress("UNCHECKED_CAST")
        return raw as? R
    }

    companion object {
        fun <T : Any, R> create(
            owner: Class<*>,
            valueType: Class<*>,
            methodNamePrefix: String? = null,
            fieldName: String? = null,
            fieldMatchIndex: Int = 0,
        ): JvmMemberAccessor<T, R> {
            val matches: (Class<*>) -> Boolean = { actual ->
                if (valueType.isInterface) valueType.isAssignableFrom(actual)
                else actual == valueType
            }
            val methodCandidates =
                owner.declaredMethods.filter { candidate ->
                    candidate.parameterCount == 0 &&
                        Modifier.isPublic(candidate.modifiers) &&
                        matches(candidate.returnType)
                }
            val method =
                methodNamePrefix?.let { prefix ->
                    methodCandidates.firstOrNull { it.name.startsWith(prefix) }
                } ?: if (methodCandidates.size == 1) methodCandidates.first() else null
            val field =
                if (method == null) {
                    val fieldCandidates = owner.declaredFields.filter { matches(it.type) }
                    val chosen =
                        fieldName?.let { name -> fieldCandidates.firstOrNull { it.name == name } }
                            ?: fieldCandidates.getOrNull(fieldMatchIndex)
                    chosen?.apply {
                        try {
                            isAccessible = true
                        } catch (_: SecurityException) {
                            // Best effort; read() returns null if inaccessible.
                        }
                    }
                } else {
                    null
                }
            return JvmMemberAccessor(method = method, field = field)
        }
    }
}

private object JvmReflectionCache {
    val id =
        JvmMemberAccessor.create<Resource, String>(
            owner = Resource::class.java,
            valueType = String::class.java,
            methodNamePrefix = "getId",
            fieldName = "id",
        )
    val items =
        JvmMemberAccessor.create<Resource, Set<ResourceItem>>(
            owner = Resource::class.java,
            valueType = Set::class.java,
            methodNamePrefix = "getItems",
            fieldName = "items",
        )
    val itemQualifiers =
        JvmMemberAccessor.create<ResourceItem, Set<Qualifier>>(
            owner = ResourceItem::class.java,
            valueType = Set::class.java,
            methodNamePrefix = "getQualifiers",
            fieldName = "qualifiers",
        )
    val itemPath =
        JvmMemberAccessor.create<ResourceItem, String>(
            owner = ResourceItem::class.java,
            valueType = String::class.java,
            methodNamePrefix = "getPath",
            fieldName = "path",
        )
    val itemOffset =
        JvmMemberAccessor.create<ResourceItem, Long>(
            owner = ResourceItem::class.java,
            valueType = Long::class.javaPrimitiveType!!,
            methodNamePrefix = "getOffset",
            fieldName = "offset",
            fieldMatchIndex = 0,
        )
    val itemSize =
        JvmMemberAccessor.create<ResourceItem, Long>(
            owner = ResourceItem::class.java,
            valueType = Long::class.javaPrimitiveType!!,
            methodNamePrefix = "getSize",
            fieldName = "size",
            fieldMatchIndex = 1,
        )
    val language =
        JvmMemberAccessor.create<ResourceEnvironment, LanguageQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = LanguageQualifier::class.java,
        )
    val script =
        JvmMemberAccessor.create<ResourceEnvironment, ScriptQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = ScriptQualifier::class.java,
        )
    val region =
        JvmMemberAccessor.create<ResourceEnvironment, RegionQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = RegionQualifier::class.java,
        )
    val theme =
        JvmMemberAccessor.create<ResourceEnvironment, ThemeQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = ThemeQualifier::class.java,
        )
    val density =
        JvmMemberAccessor.create<ResourceEnvironment, DensityQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = DensityQualifier::class.java,
        )
}
