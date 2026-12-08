@file:OptIn(InternalResourceApi::class)

package com.bumptech.glide.compose.resources

import java.lang.reflect.Field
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

// Keep each Class.getDeclaredField("<literal>") directly inside an inline initializer rather than
// routing through a helper taking (Class<*>, String): R8 full mode traces literal field lookups
// directly, preserving all inspected fields (including constant ResourceItem metadata) and
// rewriting
// the field name strings under obfuscation without needing consumerKeepRules or fieldMatchIndex.
private val resourceIdField: Field? = accessibleField {
    Resource::class.java.getDeclaredField("id")
}
private val resourceItemsField: Field? = accessibleField {
    Resource::class.java.getDeclaredField("items")
}
private val itemQualifiersField: Field? = accessibleField {
    ResourceItem::class.java.getDeclaredField("qualifiers")
}
private val itemPathField: Field? = accessibleField {
    ResourceItem::class.java.getDeclaredField("path")
}
private val itemOffsetField: Field? = accessibleField {
    ResourceItem::class.java.getDeclaredField("offset")
}
private val itemSizeField: Field? = accessibleField {
    ResourceItem::class.java.getDeclaredField("size")
}
private val envLanguageField: Field? = accessibleField {
    ResourceEnvironment::class.java.getDeclaredField("language")
}
private val envScriptField: Field? = accessibleField {
    ResourceEnvironment::class.java.getDeclaredField("script")
}
private val envRegionField: Field? = accessibleField {
    ResourceEnvironment::class.java.getDeclaredField("region")
}
private val envThemeField: Field? = accessibleField {
    ResourceEnvironment::class.java.getDeclaredField("theme")
}
private val envDensityField: Field? = accessibleField {
    ResourceEnvironment::class.java.getDeclaredField("density")
}

internal actual fun resolveDrawableResourceIdentity(
    resource: DrawableResource
): DrawableResourceIdentity? {
    val id = readField(resource, resourceIdField) as? String
    @Suppress("UNCHECKED_CAST")
    val items = readField(resource, resourceItemsField) as? Set<ResourceItem>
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
    val language = readField(environment, envLanguageField) as? LanguageQualifier
    val script = readField(environment, envScriptField) as? ScriptQualifier
    val region = readField(environment, envRegionField) as? RegionQualifier
    val theme = readField(environment, envThemeField) as? ThemeQualifier
    val density = readField(environment, envDensityField) as? DensityQualifier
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
    val qualifiers = readField(item, itemQualifiersField) as? Set<Qualifier>
    val path = readField(item, itemPathField) as? String
    val offset = readField(item, itemOffsetField) as? Long
    val size = readField(item, itemSizeField) as? Long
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

@Suppress("SwallowedException")
private inline fun accessibleField(lookup: () -> Field): Field? =
    try {
        lookup().apply { isAccessible = true }
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: SecurityException) {
        null
    }

@Suppress("SwallowedException")
private fun readField(target: Any, field: Field?): Any? =
    try {
        field?.get(target)
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: SecurityException) {
        null
    }
