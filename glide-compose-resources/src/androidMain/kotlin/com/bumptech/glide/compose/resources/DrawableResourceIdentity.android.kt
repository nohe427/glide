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
    val id = AndroidReflectionCache.id.read(resource)
    val items = AndroidReflectionCache.items.read(resource)
    val canonicalItems = items?.mapNotNull(::formatAndroidResourceItem)?.sorted()
    val hasAllItems = items != null && canonicalItems != null && canonicalItems.size == items.size
    return if (id != null && hasAllItems) {
        DrawableResourceIdentity(id = id, itemsCanonical = canonicalItems)
    } else {
        null
    }
}

internal actual fun resolveQualifiersFromEnvironment(
    environment: ResourceEnvironment
): DrawableResourceQualifiers? {
    val language = AndroidReflectionCache.language.read(environment)
    val script = AndroidReflectionCache.script.read(environment)
    val region = AndroidReflectionCache.region.read(environment)
    val theme = AndroidReflectionCache.theme.read(environment)
    val density = AndroidReflectionCache.density.read(environment)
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

private fun formatAndroidResourceItem(item: ResourceItem): String? {
    val qualifiers = AndroidReflectionCache.itemQualifiers.read(item)
    val path = AndroidReflectionCache.itemPath.read(item)
    val offset = AndroidReflectionCache.itemOffset.read(item)
    val size = AndroidReflectionCache.itemSize.read(item)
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

private class AndroidMemberAccessor<T : Any, R>(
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
        ): AndroidMemberAccessor<T, R> {
            val matches: (Class<*>) -> Boolean = { actual ->
                if (valueType.isInterface) valueType.isAssignableFrom(actual)
                else actual == valueType
            }
            val methodCandidates =
                owner.declaredMethods.filter { candidate ->
                    candidate.parameterTypes.isEmpty() &&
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
            return AndroidMemberAccessor(method = method, field = field)
        }
    }
}

private object AndroidReflectionCache {
    val id =
        AndroidMemberAccessor.create<Resource, String>(
            owner = Resource::class.java,
            valueType = String::class.java,
            methodNamePrefix = "getId",
            fieldName = "id",
        )
    val items =
        AndroidMemberAccessor.create<Resource, Set<ResourceItem>>(
            owner = Resource::class.java,
            valueType = Set::class.java,
            methodNamePrefix = "getItems",
            fieldName = "items",
        )
    val itemQualifiers =
        AndroidMemberAccessor.create<ResourceItem, Set<Qualifier>>(
            owner = ResourceItem::class.java,
            valueType = Set::class.java,
            methodNamePrefix = "getQualifiers",
            fieldName = "qualifiers",
        )
    val itemPath =
        AndroidMemberAccessor.create<ResourceItem, String>(
            owner = ResourceItem::class.java,
            valueType = String::class.java,
            methodNamePrefix = "getPath",
            fieldName = "path",
        )
    val itemOffset =
        AndroidMemberAccessor.create<ResourceItem, Long>(
            owner = ResourceItem::class.java,
            valueType = Long::class.javaPrimitiveType!!,
            methodNamePrefix = "getOffset",
            fieldName = "offset",
            fieldMatchIndex = 0,
        )
    val itemSize =
        AndroidMemberAccessor.create<ResourceItem, Long>(
            owner = ResourceItem::class.java,
            valueType = Long::class.javaPrimitiveType!!,
            methodNamePrefix = "getSize",
            fieldName = "size",
            fieldMatchIndex = 1,
        )
    val language =
        AndroidMemberAccessor.create<ResourceEnvironment, LanguageQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = LanguageQualifier::class.java,
        )
    val script =
        AndroidMemberAccessor.create<ResourceEnvironment, ScriptQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = ScriptQualifier::class.java,
        )
    val region =
        AndroidMemberAccessor.create<ResourceEnvironment, RegionQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = RegionQualifier::class.java,
        )
    val theme =
        AndroidMemberAccessor.create<ResourceEnvironment, ThemeQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = ThemeQualifier::class.java,
        )
    val density =
        AndroidMemberAccessor.create<ResourceEnvironment, DensityQualifier>(
            owner = ResourceEnvironment::class.java,
            valueType = DensityQualifier::class.java,
        )
}
