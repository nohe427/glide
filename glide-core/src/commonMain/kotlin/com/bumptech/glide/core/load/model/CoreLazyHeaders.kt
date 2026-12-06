package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.concurrent.Volatile

/** Thread-safe wrapper for HTTP headers that are constructed lazily via [CoreLazyHeaderFactory]. */
public class CoreLazyHeaders
internal constructor(private val headers: Map<String, List<CoreLazyHeaderFactory>>) : CoreHeaders {
    private val lock = ReentrantLock()
    @Volatile private var combinedHeaders: Map<String, String>? = null

    override fun getHeaders(): Map<String, String> {
        var current = combinedHeaders
        if (current == null) {
            lock.withLock {
                current = combinedHeaders
                if (current == null) {
                    current = generateHeaders()
                    combinedHeaders = current
                }
            }
        }
        return current ?: emptyMap()
    }

    private fun generateHeaders(): Map<String, String> {
        val result = LinkedHashMap<String, String>(headers.size)
        for ((key, factories) in headers) {
            val combined = buildHeaderValue(factories)
            if (combined.isNotEmpty()) {
                result[key] = combined
            }
        }
        return result
    }

    private fun buildHeaderValue(factories: List<CoreLazyHeaderFactory>): String {
        val sb = StringBuilder()
        for (factory in factories) {
            val header = factory.buildHeader()
            if (!header.isNullOrEmpty()) {
                if (sb.isNotEmpty()) {
                    sb.append(',')
                }
                sb.append(header)
            }
        }
        return sb.toString()
    }

    override fun equals(other: Any?): Boolean = other is CoreLazyHeaders && headers == other.headers

    override fun hashCode(): Int = headers.hashCode()

    override fun toString(): String = "CoreLazyHeaders{headers=$headers}"

    /**
     * Mutable builder for [CoreLazyHeaders] supporting copy-on-modify defaults and lazy header
     * factories. This class is not thread-safe.
     */
    public class Builder {
        private var copyOnModify: Boolean = true
        private var headers: MutableMap<String, MutableList<CoreLazyHeaderFactory>> =
            DEFAULT_HEADERS.toMutableHeaders()
        private var isUserAgentDefault: Boolean = true

        /** Adds an eager header [value] for [key] and returns this builder. */
        public fun addHeader(key: String, value: String): Builder =
            addHeader(key, StringHeaderFactory(value))

        /** Adds a lazy [factory] for [key] and returns this builder. */
        public fun addHeader(key: String, factory: CoreLazyHeaderFactory): Builder {
            if (isUserAgentDefault && USER_AGENT_HEADER.equals(key, ignoreCase = true)) {
                return setHeader(key, factory)
            }
            copyIfNecessary()
            getFactories(key).add(factory)
            return this
        }

        /**
         * Replaces all existing values for [key] with [value], or removes [key] if [value] is
         * `null`.
         */
        public fun setHeader(key: String, value: String?): Builder =
            setHeader(key, value?.let(::StringHeaderFactory))

        /**
         * Replaces all existing factories for [key] with [factory], or removes [key] if [factory]
         * is `null`.
         */
        public fun setHeader(key: String, factory: CoreLazyHeaderFactory?): Builder {
            copyIfNecessary()
            val isUserAgentKey = USER_AGENT_HEADER.equals(key, ignoreCase = true)
            if (isUserAgentDefault && isUserAgentKey) {
                headers.remove(USER_AGENT_HEADER)
            }
            if (factory == null) {
                headers.remove(key)
            } else {
                val factories = getFactories(key)
                factories.clear()
                factories.add(factory)
            }
            if (isUserAgentDefault && isUserAgentKey) {
                isUserAgentDefault = false
            }
            return this
        }

        /** Returns a new immutable [CoreLazyHeaders] snapshot. */
        public fun build(): CoreLazyHeaders {
            copyOnModify = true
            return CoreLazyHeaders(headers)
        }

        private fun getFactories(key: String): MutableList<CoreLazyHeaderFactory> =
            headers.getOrPut(key) { ArrayList() }

        private fun copyIfNecessary() {
            if (copyOnModify) {
                copyOnModify = false
                headers = headers.toMutableHeaders()
            }
        }

        public companion object {
            private const val USER_AGENT_HEADER = "User-Agent"
            private const val MIN_PRINTABLE_EXCLUSIVE = '\u001f'
            private const val MAX_PRINTABLE_EXCLUSIVE = '\u007f'
            private val DEFAULT_USER_AGENT: String? = getSanitizedUserAgent()
            private val DEFAULT_HEADERS: Map<String, List<CoreLazyHeaderFactory>> = buildMap {
                val ua = DEFAULT_USER_AGENT
                if (!ua.isNullOrEmpty()) {
                    put(USER_AGENT_HEADER, listOf(StringHeaderFactory(ua)))
                }
            }

            /**
             * Returns the platform default User-Agent sanitized so all characters are printable
             * ASCII (`'\u0020'..'\u007e'`) or horizontal tab (`'\t'`), replacing invalid characters
             * with `'?'`.
             */
            public fun getSanitizedUserAgent(): String? = sanitizeUserAgent(defaultUserAgent())

            internal fun sanitizeUserAgent(rawUserAgent: String?): String? {
                if (rawUserAgent.isNullOrEmpty()) {
                    return rawUserAgent
                }
                val sb = StringBuilder(rawUserAgent.length)
                for (c in rawUserAgent) {
                    if ((c > MIN_PRINTABLE_EXCLUSIVE || c == '\t') && c < MAX_PRINTABLE_EXCLUSIVE) {
                        sb.append(c)
                    } else {
                        sb.append('?')
                    }
                }
                return sb.toString()
            }

            private fun Map<String, List<CoreLazyHeaderFactory>>.toMutableHeaders():
                MutableMap<String, MutableList<CoreLazyHeaderFactory>> {
                val copy = LinkedHashMap<String, MutableList<CoreLazyHeaderFactory>>(size)
                for ((k, v) in this) {
                    copy[k] = ArrayList(v)
                }
                return copy
            }
        }
    }

    internal class StringHeaderFactory(private val value: String) : CoreLazyHeaderFactory {
        override fun buildHeader(): String = value

        override fun equals(other: Any?): Boolean =
            other is StringHeaderFactory && value == other.value

        override fun hashCode(): Int = value.hashCode()

        override fun toString(): String = "StringHeaderFactory{value='$value'}"
    }
}
