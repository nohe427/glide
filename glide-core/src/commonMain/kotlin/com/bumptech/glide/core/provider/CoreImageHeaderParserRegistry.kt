package com.bumptech.glide.core.provider

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreImageHeaderParser

/** Thread-safe ordered registry of [CoreImageHeaderParser] instances. */
public class CoreImageHeaderParserRegistry {
    private val lock = ReentrantLock()
    private val parsers = ArrayList<CoreImageHeaderParser>()

    /** Returns an immutable snapshot of all registered [CoreImageHeaderParser]s. */
    public fun getParsers(): List<CoreImageHeaderParser> = lock.withLock { parsers.toList() }

    /** Registers [parser] at the end of the parser list. */
    public fun add(parser: CoreImageHeaderParser) {
        lock.withLock { parsers.add(parser) }
    }
}
