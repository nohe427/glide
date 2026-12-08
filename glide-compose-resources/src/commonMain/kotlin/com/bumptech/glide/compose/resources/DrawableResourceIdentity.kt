@file:OptIn(InternalResourceApi::class)

package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import org.jetbrains.compose.resources.DensityQualifier
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.LanguageQualifier
import org.jetbrains.compose.resources.Qualifier
import org.jetbrains.compose.resources.RegionQualifier
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.ScriptQualifier
import org.jetbrains.compose.resources.ThemeQualifier

private const val MAX_REMEMBERED_ENVIRONMENTS = 16
private const val HASH_MULTIPLIER = 31

private val rememberedEnvironmentLock = ReentrantLock()
private val rememberedEnvironments =
    ArrayList<Pair<ResourceEnvironment, DrawableResourceQualifiers>>()

internal class DrawableResourceIdentity(val id: String, val itemsCanonical: List<String>) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is DrawableResourceIdentity &&
                id == other.id &&
                itemsCanonical == other.itemsCanonical)

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = HASH_MULTIPLIER * result + itemsCanonical.hashCode()
        return result
    }
}

internal expect fun resolveDrawableResourceIdentity(
    resource: DrawableResource
): DrawableResourceIdentity?

internal expect fun resolveQualifiersFromEnvironment(
    environment: ResourceEnvironment
): DrawableResourceQualifiers?

internal fun recordRememberedEnvironmentQualifiers(
    environment: ResourceEnvironment,
    qualifiers: DrawableResourceQualifiers,
) {
    rememberedEnvironmentLock.withLock {
        var foundIndex = -1
        for (i in 0 until rememberedEnvironments.size) {
            if (rememberedEnvironments[i].first == environment) {
                foundIndex = i
                break
            }
        }
        if (foundIndex >= 0) {
            if (rememberedEnvironments[foundIndex].second != qualifiers) {
                rememberedEnvironments[foundIndex] = environment to qualifiers
            }
        } else {
            if (rememberedEnvironments.size >= MAX_REMEMBERED_ENVIRONMENTS) {
                rememberedEnvironments.removeAt(0)
            }
            rememberedEnvironments.add(environment to qualifiers)
        }
    }
}

internal fun findRememberedEnvironmentQualifiers(
    environment: ResourceEnvironment
): DrawableResourceQualifiers? =
    rememberedEnvironmentLock.withLock {
        var matched: DrawableResourceQualifiers? = null
        for (i in 0 until rememberedEnvironments.size) {
            val entry = rememberedEnvironments[i]
            if (entry.first == environment) {
                matched = entry.second
                break
            }
        }
        matched
    }

internal fun canonicalizeQualifier(qualifier: Qualifier): String =
    when (qualifier) {
        is LanguageQualifier -> "lang=${qualifier.language}"
        is ScriptQualifier -> "script=${qualifier.script}"
        is RegionQualifier -> "region=${qualifier.region}"
        is ThemeQualifier -> "theme=${if (qualifier == ThemeQualifier.DARK) "dark" else "light"}"
        is DensityQualifier -> "dpi=${qualifier.dpi}"
        else -> qualifier.toString()
    }

internal fun formatCanonicalResourceItem(
    qualifiers: Set<Qualifier>,
    path: String,
    offset: Long,
    size: Long,
): String {
    val parts = ArrayList<String>(qualifiers.size)
    for (qualifier in qualifiers) {
        parts.add(canonicalizeQualifier(qualifier))
    }
    parts.sort()
    return buildString {
        append("path=").append(path).append(";offset=").append(offset)
        append(";size=").append(size).append(";qualifiers=[")
        for (i in parts.indices) {
            if (i > 0) append(',')
            append(parts[i])
        }
        append(']')
    }
}
