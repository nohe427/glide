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

private val resourceIdMember =
    findReflectiveMember(Resource::class.java, String::class.java, "getId", "id", 0)
private val resourceItemsMember =
    findReflectiveMember(Resource::class.java, Set::class.java, "getItems", "items", 0)
private val itemQualifiersMember =
    findReflectiveMember(
        ResourceItem::class.java,
        Set::class.java,
        "getQualifiers",
        "qualifiers",
        0,
    )
private val itemPathMember =
    findReflectiveMember(ResourceItem::class.java, String::class.java, "getPath", "path", 0)
private val itemOffsetMember =
    findReflectiveMember(ResourceItem::class.java, java.lang.Long.TYPE, "getOffset", "offset", 0)
private val itemSizeMember =
    findReflectiveMember(ResourceItem::class.java, java.lang.Long.TYPE, "getSize", "size", 1)
private val envLanguageMember = findEnvMember(LanguageQualifier::class.java)
private val envScriptMember = findEnvMember(ScriptQualifier::class.java)
private val envRegionMember = findEnvMember(RegionQualifier::class.java)
private val envThemeMember = findEnvMember(ThemeQualifier::class.java)
private val envDensityMember = findEnvMember(DensityQualifier::class.java)

internal actual fun resolveDrawableResourceIdentity(
    resource: DrawableResource
): DrawableResourceIdentity? {
    val id = readRawReflectiveMember(resource, resourceIdMember) as? String
    @Suppress("UNCHECKED_CAST")
    val items = readRawReflectiveMember(resource, resourceItemsMember) as? Set<ResourceItem>
    val canonicalItems =
        if (id != null && items != null) formatAndroidResourceItems(items) else null
    return if (id != null && canonicalItems != null) {
        DrawableResourceIdentity(id = id, itemsCanonical = canonicalItems)
    } else {
        null
    }
}

private fun formatAndroidResourceItems(items: Set<ResourceItem>): List<String>? {
    val canonicalItems = ArrayList<String>(items.size)
    for (item in items) {
        val formatted = formatAndroidResourceItem(item) ?: return null
        canonicalItems.add(formatted)
    }
    canonicalItems.sort()
    return canonicalItems
}

internal actual fun resolveQualifiersFromEnvironment(
    environment: ResourceEnvironment
): DrawableResourceQualifiers? {
    val language = readRawReflectiveMember(environment, envLanguageMember) as? LanguageQualifier
    val script = readRawReflectiveMember(environment, envScriptMember) as? ScriptQualifier
    val region = readRawReflectiveMember(environment, envRegionMember) as? RegionQualifier
    val theme = readRawReflectiveMember(environment, envThemeMember) as? ThemeQualifier
    val density = readRawReflectiveMember(environment, envDensityMember) as? DensityQualifier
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
    @Suppress("UNCHECKED_CAST")
    val qualifiers = readRawReflectiveMember(item, itemQualifiersMember) as? Set<Qualifier>
    val path = readRawReflectiveMember(item, itemPathMember) as? String
    val offset = readRawReflectiveMember(item, itemOffsetMember) as? Long
    val size = readRawReflectiveMember(item, itemSizeMember) as? Long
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

private fun findEnvMember(valueType: Class<*>): Any? =
    findReflectiveMember(ResourceEnvironment::class.java, valueType, null, null, 0)

private fun findReflectiveMember(
    owner: Class<*>,
    valueType: Class<*>,
    methodNamePrefix: String?,
    fieldName: String?,
    fieldMatchIndex: Int,
): Any? =
    findPublicGetterMethod(owner, valueType, methodNamePrefix)
        ?: findMatchingField(owner, valueType, fieldName, fieldMatchIndex)

private fun findPublicGetterMethod(
    owner: Class<*>,
    valueType: Class<*>,
    methodNamePrefix: String?,
): Method? {
    var singleMethod: Method? = null
    var methodCount = 0
    for (candidate in owner.declaredMethods) {
        val isMatch =
            candidate.parameterTypes.isEmpty() &&
                Modifier.isPublic(candidate.modifiers) &&
                valueType.isAssignableFrom(candidate.returnType)
        if (!isMatch) {
            continue
        }
        if (methodNamePrefix != null && candidate.name.startsWith(methodNamePrefix)) {
            return candidate
        }
        singleMethod = candidate
        methodCount++
    }
    return if (methodNamePrefix == null && methodCount == 1) singleMethod else null
}

private fun findMatchingField(
    owner: Class<*>,
    valueType: Class<*>,
    fieldName: String?,
    fieldMatchIndex: Int,
): Field? {
    var matchIndex = 0
    var fallback: Field? = null
    for (field in owner.declaredFields) {
        if (valueType.isAssignableFrom(field.type)) {
            if (fieldName != null && field.name == fieldName) {
                fallback = field
                break
            }
            if (matchIndex == fieldMatchIndex) {
                fallback = field
            }
            matchIndex++
        }
    }
    if (fallback != null) {
        try {
            fallback.isAccessible = true
        } catch (_: SecurityException) {
            // Best effort; readRawReflectiveMember returns null if inaccessible.
        }
    }
    return fallback
}

@Suppress("SwallowedException")
private fun readRawReflectiveMember(target: Any, member: Any?): Any? =
    try {
        when (member) {
            is Method -> member.invoke(target)
            is Field -> member.get(target)
            else -> null
        }
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: SecurityException) {
        null
    }
