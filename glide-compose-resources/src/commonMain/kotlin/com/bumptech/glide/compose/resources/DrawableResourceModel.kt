package com.bumptech.glide.compose.resources

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.intl.Locale
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.KeyDigest
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.jetbrains.compose.resources.rememberResourceEnvironment

/**
 * Explicit, cross-restart-deterministic representation of Compose Multiplatform resource
 * environment qualifiers (density bucket, dark theme, language, script, and region).
 *
 * Unlike [ResourceEnvironment] (whose internal qualifier fields are not exposed publicly and whose
 * enum hash codes are process-local on JVM/Android), [DrawableResourceQualifiers] contributes a
 * canonical UTF-8 representation to [DrawableResourceKey.updateDiskCacheKey] and
 * [com.bumptech.glide.core.load.CoreOptions].
 */
@Immutable
public class DrawableResourceQualifiers(
    /** Canonical density bucket in DPI (`120`, `160`, `240`, `320`, `480`, or `640`). */
    public val densityDpi: Int,
    /** Whether dark theme is active. */
    public val isDarkTheme: Boolean,
    /** BCP-47 language subtag (e.g. `"en"`, `"fr"`), or empty string if unspecified. */
    public val language: String,
    /** BCP-47 script subtag (e.g. `"Latn"`, `"Hans"`), or empty string if unspecified. */
    public val script: String = "",
    /** BCP-47 region subtag (e.g. `"US"`, `"CA"`), or empty string if unspecified. */
    public val region: String = "",
) {
    /** Returns a stable canonical string encoding all qualifiers for disk cache key hashing. */
    public fun canonicalKey(): String =
        "lang=$language;script=$script;region=$region;" +
            "theme=${if (isDarkTheme) "dark" else "light"};dpi=$densityDpi"

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is DrawableResourceQualifiers &&
                densityDpi == other.densityDpi &&
                isDarkTheme == other.isDarkTheme &&
                language == other.language &&
                script == other.script &&
                region == other.region)

    override fun hashCode(): Int {
        var result = densityDpi
        result = HASH_MULTIPLIER * result + isDarkTheme.hashCode()
        result = HASH_MULTIPLIER * result + language.hashCode()
        result = HASH_MULTIPLIER * result + script.hashCode()
        result = HASH_MULTIPLIER * result + region.hashCode()
        return result
    }

    override fun toString(): String = "DrawableResourceQualifiers(${canonicalKey()})"

    public companion object {
        private const val HASH_MULTIPLIER = 31
        private const val DENSITY_LDPI_THRESHOLD = 0.75f
        private const val DENSITY_MDPI_THRESHOLD = 1.0f
        private const val DENSITY_HDPI_THRESHOLD = 1.5f
        private const val DENSITY_XHDPI_THRESHOLD = 2.0f
        private const val DENSITY_XXHDPI_THRESHOLD = 3.0f
        private const val DPI_LDPI = 120
        private const val DPI_MDPI = 160
        private const val DPI_HDPI = 240
        private const val DPI_XHDPI = 320
        private const val DPI_XXHDPI = 480
        private const val DPI_XXXHDPI = 640

        /** Maps a floating-point Compose [density] scale factor to a canonical DPI bucket. */
        public fun bucketDpiFromDensity(density: Float): Int =
            when {
                density <= DENSITY_LDPI_THRESHOLD -> DPI_LDPI
                density <= DENSITY_MDPI_THRESHOLD -> DPI_MDPI
                density <= DENSITY_HDPI_THRESHOLD -> DPI_HDPI
                density <= DENSITY_XHDPI_THRESHOLD -> DPI_XHDPI
                density <= DENSITY_XXHDPI_THRESHOLD -> DPI_XXHDPI
                else -> DPI_XXXHDPI
            }

        /** Maps a raw integer [dpi] to the matching Compose Resources canonical DPI bucket. */
        public fun bucketDpiFromValue(dpi: Int): Int =
            when {
                dpi <= DPI_LDPI -> DPI_LDPI
                dpi <= DPI_MDPI -> DPI_MDPI
                dpi <= DPI_HDPI -> DPI_HDPI
                dpi <= DPI_XHDPI -> DPI_XHDPI
                dpi <= DPI_XXHDPI -> DPI_XXHDPI
                else -> DPI_XXXHDPI
            }

        /**
         * Creates [DrawableResourceQualifiers] normalizing [density] into a canonical DPI bucket.
         */
        public fun fromDensity(
            density: Float,
            isDarkTheme: Boolean,
            language: String,
            script: String = "",
            region: String = "",
        ): DrawableResourceQualifiers =
            DrawableResourceQualifiers(
                densityDpi = bucketDpiFromDensity(density),
                isDarkTheme = isDarkTheme,
                language = language,
                script = script,
                region = region,
            )

        /**
         * Creates [DrawableResourceQualifiers] normalizing raw [dpi] into a canonical DPI bucket.
         */
        public fun fromDpi(
            dpi: Int,
            isDarkTheme: Boolean,
            language: String,
            script: String = "",
            region: String = "",
        ): DrawableResourceQualifiers =
            DrawableResourceQualifiers(
                densityDpi = bucketDpiFromValue(dpi),
                isDarkTheme = isDarkTheme,
                language = language,
                script = script,
                region = region,
            )

        internal fun fromBcp47Tag(
            tag: String,
            density: Float,
            isDarkTheme: Boolean,
        ): DrawableResourceQualifiers =
            fromBcp47TagWithDpi(
                tag = tag,
                dpi = bucketDpiFromDensity(density),
                isDarkTheme = isDarkTheme,
            )

        internal fun fromBcp47TagWithDpi(
            tag: String,
            dpi: Int,
            isDarkTheme: Boolean,
        ): DrawableResourceQualifiers =
            Bcp47TagParser.parse(tag = tag, dpi = dpi, isDarkTheme = isDarkTheme)
    }
}

private object Bcp47TagParser {
    private const val SCRIPT_SUBTAG_LENGTH = 4
    private const val SCRIPT_LAST_OFFSET = 3
    private const val REGION_ISO_LENGTH = 2
    private const val REGION_UN_LENGTH = 3
    private const val ASCII_CASE_DELTA = 32
    private const val MAX_ASCII = '\u007F'

    fun parse(tag: String, dpi: Int, isDarkTheme: Boolean): DrawableResourceQualifiers {
        val end = findTrimmedTagEnd(tag)
        var cursor = skipLeadingWhitespace(tag, end)
        var language = ""
        var script = ""
        var region = ""
        var subtagIndex = 0
        while (cursor < end && (script.isEmpty() || region.isEmpty())) {
            val tokenEnd = findSubtagEnd(tag, cursor, end)
            val tokenLen = tokenEnd - cursor
            if (subtagIndex == 0) {
                if (tokenLen > 0) {
                    language = subtagLowercase(tag, cursor, tokenEnd)
                }
            } else if (tokenLen == 1) {
                break
            } else if (
                script.isEmpty() &&
                    tokenLen == SCRIPT_SUBTAG_LENGTH &&
                    isAsciiLetters(tag, cursor, tokenEnd)
            ) {
                script = asciiTitlecase4(tag, cursor)
            } else if (region.isEmpty() && isRegionToken(tag, cursor, tokenEnd, tokenLen)) {
                region = subtagUppercase(tag, cursor, tokenEnd)
            }
            subtagIndex++
            cursor = tokenEnd + 1
        }
        return DrawableResourceQualifiers.fromDpi(
            dpi = dpi,
            isDarkTheme = isDarkTheme,
            language = language,
            script = script,
            region = region,
        )
    }

    private fun findTrimmedTagEnd(tag: String): Int {
        val atIndex = tag.indexOf('@')
        var end = if (atIndex >= 0) atIndex else tag.length
        while (end > 0 && tag[end - 1].isWhitespace()) {
            end--
        }
        return end
    }

    private fun skipLeadingWhitespace(tag: String, end: Int): Int {
        var start = 0
        while (start < end && tag[start].isWhitespace()) {
            start++
        }
        return start
    }

    private fun findSubtagEnd(tag: String, cursor: Int, end: Int): Int {
        var tokenEnd = cursor
        while (tokenEnd < end && tag[tokenEnd] != '-' && tag[tokenEnd] != '_') {
            tokenEnd++
        }
        return tokenEnd
    }

    private fun isRegionToken(tag: String, start: Int, end: Int, len: Int): Boolean =
        (len == REGION_ISO_LENGTH && isAsciiLetters(tag, start, end)) ||
            (len == REGION_UN_LENGTH && isAsciiDigits(tag, start, end))

    private fun isAsciiLetters(tag: String, start: Int, end: Int): Boolean {
        for (i in start until end) {
            val ch = tag[i]
            if (ch !in 'A'..'Z' && ch !in 'a'..'z') {
                return false
            }
        }
        return true
    }

    private fun isAsciiDigits(tag: String, start: Int, end: Int): Boolean {
        for (i in start until end) {
            if (tag[i] !in '0'..'9') {
                return false
            }
        }
        return true
    }

    private fun subtagLowercase(tag: String, start: Int, end: Int): String {
        for (i in start until end) {
            if (tag[i] in 'A'..'Z' || tag[i] > MAX_ASCII) {
                return tag.substring(start, end).lowercase()
            }
        }
        return tag.substring(start, end)
    }

    private fun subtagUppercase(tag: String, start: Int, end: Int): String {
        for (i in start until end) {
            if (tag[i] in 'a'..'z' || tag[i] > MAX_ASCII) {
                return tag.substring(start, end).uppercase()
            }
        }
        return tag.substring(start, end)
    }

    private fun asciiTitlecase4(tag: String, start: Int): String {
        val c0 = tag[start]
        val c1 = tag[start + 1]
        val c2 = tag[start + 2]
        val c3 = tag[start + SCRIPT_LAST_OFFSET]
        return charArrayOf(
                if (c0 in 'a'..'z') (c0.code - ASCII_CASE_DELTA).toChar() else c0,
                if (c1 in 'A'..'Z') (c1.code + ASCII_CASE_DELTA).toChar() else c1,
                if (c2 in 'A'..'Z') (c2.code + ASCII_CASE_DELTA).toChar() else c2,
                if (c3 in 'A'..'Z') (c3.code + ASCII_CASE_DELTA).toChar() else c3,
            )
            .concatToString()
    }
}

/**
 * [CoreKey] uniquely identifying a [DrawableResource] together with its resolved
 * [ResourceEnvironment] and [DrawableResourceQualifiers] across memory and disk caches.
 *
 * Updating density, dark theme, language, script, or region invalidates both in-memory equality and
 * [updateDiskCacheKey] digests cleanly.
 */
public class DrawableResourceKey(
    /** Target Compose Multiplatform [DrawableResource]. */
    public val resource: DrawableResource,
    /** Resolved [ResourceEnvironment] used to select the resource variant. */
    public val environment: ResourceEnvironment,
    /** Explicit configuration qualifiers used for deterministic disk cache hashing. */
    public val qualifiers: DrawableResourceQualifiers? = null,
) : CoreKey {
    internal val resourceIdentity: DrawableResourceIdentity? =
        resolveDrawableResourceIdentity(resource)
    private val effectiveQualifiers: DrawableResourceQualifiers? =
        qualifiers ?: resolveQualifiersFromEnvironment(environment)

    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.updateUtf8(KEY_PREFIX)
        val identity = resourceIdentity
        if (identity != null) {
            digest.updateByte(TAG_RESOURCE_IDENTITY)
            digest.updateLengthPrefixedUtf8(identity.id)
            digest.updateInt(identity.itemsCanonical.size)
            for (item in identity.itemsCanonical) {
                digest.updateLengthPrefixedUtf8(item)
            }
        } else {
            digest.updateByte(TAG_RESOURCE_HASH)
            digest.updateInt(resource.hashCode())
        }
        val resolved = effectiveQualifiers
        if (resolved != null) {
            digest.updateByte(TAG_CANONICAL_QUALIFIERS)
            digest.updateLengthPrefixedUtf8(resolved.canonicalKey())
        } else {
            digest.updateByte(TAG_UNRESOLVED_ENVIRONMENT)
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is DrawableResourceKey &&
                hasSameDrawableResource(
                    resourceIdentity,
                    resource,
                    other.resourceIdentity,
                    other.resource,
                ) &&
                environment == other.environment &&
                effectiveQualifiers == other.effectiveQualifiers)

    override fun hashCode(): Int {
        var result = resourceIdentity?.hashCode() ?: resource.hashCode()
        result = HASH_MULTIPLIER * result + (effectiveQualifiers?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "DrawableResourceKey(resource=${resourceIdentity?.id ?: resource.hashCode()}, " +
            "qualifiers=$effectiveQualifiers)"

    private companion object {
        private const val HASH_MULTIPLIER = 31
        private const val KEY_PREFIX = "com.bumptech.glide.compose.resources.DrawableResourceKey:"
        private const val TAG_RESOURCE_IDENTITY: Byte = 1
        private const val TAG_RESOURCE_HASH: Byte = 2
        private const val TAG_CANONICAL_QUALIFIERS: Byte = 1
        private const val TAG_UNRESOLVED_ENVIRONMENT: Byte = 2
    }
}

/**
 * Environment-aware model wrapping a [DrawableResource] alongside its [ResourceEnvironment] and
 * [DrawableResourceQualifiers].
 *
 * Pass the result of [rememberDrawableResourceModel] to `GlideImage(model = ...)` so configuration
 * changes (density, dark theme, locale) automatically recompose and invalidate Glide's caches.
 */
@Immutable
public class DrawableResourceModel(
    /** The Compose Multiplatform [DrawableResource] to load. */
    public val resource: DrawableResource,
    /** The [ResourceEnvironment] used to resolve qualifier-matched variants. */
    public val environment: ResourceEnvironment,
    qualifiers: DrawableResourceQualifiers? = null,
) {
    /** Explicit configuration qualifiers captured for deterministic disk cache invalidation. */
    public val qualifiers: DrawableResourceQualifiers? =
        if (qualifiers === UNSPECIFIED_QUALIFIERS) {
            resolveQualifiersFromEnvironment(environment)
                ?: currentSystemDrawableResourceQualifiers()
        } else {
            qualifiers
        }
    private val resourceIdentity: DrawableResourceIdentity? =
        resolveDrawableResourceIdentity(resource)
    private val effectiveQualifiers: DrawableResourceQualifiers? =
        this.qualifiers ?: resolveQualifiersFromEnvironment(environment)

    /**
     * Wraps [resource] using [getSystemResourceEnvironment] and system configuration qualifiers.
     */
    public constructor(
        resource: DrawableResource
    ) : this(
        resource = resource,
        environment = getSystemResourceEnvironment(),
        qualifiers = UNSPECIFIED_QUALIFIERS,
    )

    /** Builds the corresponding [DrawableResourceKey] for Glide caching. */
    public fun toKey(): DrawableResourceKey =
        DrawableResourceKey(resource = resource, environment = environment, qualifiers = qualifiers)

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is DrawableResourceModel &&
                hasSameDrawableResource(
                    resourceIdentity,
                    resource,
                    other.resourceIdentity,
                    other.resource,
                ) &&
                environment == other.environment &&
                effectiveQualifiers == other.effectiveQualifiers)

    override fun hashCode(): Int {
        var result = resourceIdentity?.hashCode() ?: resource.hashCode()
        result = HASH_MULTIPLIER * result + (effectiveQualifiers?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "DrawableResourceModel(resource=${resourceIdentity?.id ?: resource.hashCode()}, " +
            "qualifiers=$effectiveQualifiers)"

    private companion object {
        private const val HASH_MULTIPLIER = 31
        private val UNSPECIFIED_QUALIFIERS = DrawableResourceQualifiers(0, false, "")
    }
}

/**
 * Remembers an environment-aware [DrawableResourceModel] for [resource] backed by
 * [rememberResourceEnvironment] and current Compose qualifiers (`LocalDensity`,
 * `isSystemInDarkTheme`, and `Locale.current`).
 */
@Composable
public fun rememberDrawableResourceModel(resource: DrawableResource): DrawableResourceModel {
    val environment = rememberResourceEnvironment()
    val qualifiers = rememberDrawableResourceQualifiers(environment)
    return remember(resource, environment, qualifiers) {
        DrawableResourceModel(
            resource = resource,
            environment = environment,
            qualifiers = qualifiers,
        )
    }
}

private fun hasSameDrawableResource(
    leftIdentity: DrawableResourceIdentity?,
    leftResource: DrawableResource,
    rightIdentity: DrawableResourceIdentity?,
    rightResource: DrawableResource,
): Boolean =
    if (leftIdentity != null && rightIdentity != null) {
        leftIdentity == rightIdentity
    } else {
        leftResource == rightResource
    }

private fun KeyDigest.updateLengthPrefixedUtf8(value: String) {
    val bytes = value.encodeToByteArray()
    updateInt(bytes.size)
    update(bytes)
}

@Composable
internal fun rememberDrawableResourceQualifiers(
    environment: ResourceEnvironment
): DrawableResourceQualifiers {
    val density = LocalDensity.current.density
    val isDarkTheme = isSystemInDarkTheme()
    val locale = Locale.current
    return remember(environment, density, isDarkTheme, locale) {
        val resolved =
            resolveQualifiersFromEnvironment(environment)
                ?: DrawableResourceQualifiers.fromDensity(
                    density = density,
                    isDarkTheme = isDarkTheme,
                    language = locale.language,
                    script = locale.script,
                    region = locale.region,
                )
        recordRememberedEnvironmentQualifiers(environment, resolved)
        resolved
    }
}

@Composable
internal fun rememberCurrentDrawableResourceQualifiers(): DrawableResourceQualifiers {
    val density = LocalDensity.current.density
    val isDarkTheme = isSystemInDarkTheme()
    val locale = Locale.current
    return remember(density, isDarkTheme, locale) {
        DrawableResourceQualifiers.fromDensity(
            density = density,
            isDarkTheme = isDarkTheme,
            language = locale.language,
            script = locale.script,
            region = locale.region,
        )
    }
}

internal expect fun currentSystemDrawableResourceQualifiers(): DrawableResourceQualifiers
